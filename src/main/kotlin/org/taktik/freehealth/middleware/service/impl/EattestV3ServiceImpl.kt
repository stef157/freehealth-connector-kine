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

import org.taktik.connector.technical.ws.domain.withTransactionRequest
import be.cin.encrypted.BusinessContent
import be.cin.encrypted.EncryptedKnownContent
import be.fgov.ehealth.etee.crypto.utils.KeyManager
import be.fgov.ehealth.messageservices.mycarenet.core.v1.RequestType
import be.fgov.ehealth.messageservices.mycarenet.core.v1.SendTransactionRequest
import be.fgov.ehealth.messageservices.mycarenet.core.v1.SendTransactionResponse
import be.fgov.ehealth.mycarenet.attest.protocol.v3.CancelAttestationRequest
import be.fgov.ehealth.mycarenet.commons.core.v4.*
import be.fgov.ehealth.mycarenet.commons.core.v4.PackageType
import be.fgov.ehealth.standards.kmehr.mycarenet.cd.v1.*
import be.fgov.ehealth.standards.kmehr.mycarenet.cd.v1.CDCONTENTschemes.*
import be.fgov.ehealth.standards.kmehr.mycarenet.cd.v1.CDCONTENTschemes.LOCAL
import be.fgov.ehealth.standards.kmehr.mycarenet.cd.v1.CDITEMschemes.CD_ITEM
import be.fgov.ehealth.standards.kmehr.mycarenet.cd.v1.CDITEMschemes.CD_ITEM_MYCARENET
import be.fgov.ehealth.standards.kmehr.mycarenet.cd.v1.CDTRANSACTIONschemes.CD_TRANSACTION_MYCARENET
import be.fgov.ehealth.standards.kmehr.mycarenet.dt.v1.TextType
import be.fgov.ehealth.standards.kmehr.mycarenet.id.v1.*
import be.fgov.ehealth.standards.kmehr.mycarenet.schema.v1.*
import be.fgov.ehealth.technicalconnector.signature.AdvancedElectronicSignatureEnumeration
import be.fgov.ehealth.technicalconnector.signature.SignatureBuilderFactory
import be.fgov.ehealth.technicalconnector.signature.domain.SignatureVerificationError
import be.fgov.ehealth.technicalconnector.signature.domain.SignatureVerificationResult
import be.fgov.ehealth.technicalconnector.signature.transformers.EncapsulationTransformer
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.apache.commons.codec.binary.Base64
import org.apache.commons.lang3.StringUtils
import org.joda.time.DateTime
import org.slf4j.LoggerFactory
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import org.taktik.connector.business.mycarenet.attest.domain.AttestV3BuilderResponse
import org.taktik.connector.business.mycarenet.attest.domain.InputReference
import org.taktik.connector.business.mycarenet.attestv3.mappers.BlobMapper
import org.taktik.connector.business.mycarenetcommons.builders.util.BlobUtil
import org.taktik.connector.business.mycarenetdomaincommons.builders.BlobBuilderFactory
import org.taktik.connector.business.mycarenetdomaincommons.util.McnConfigUtil
import org.taktik.connector.technical.config.ConfigFactory
import org.taktik.connector.technical.exception.TechnicalConnectorException
import org.taktik.connector.technical.exception.TechnicalConnectorExceptionValues
import org.taktik.connector.technical.exception.MarshallingException
import org.taktik.connector.technical.exception.UnsealConnectorException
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
import org.taktik.freehealth.middleware.dto.eattest.Eattest
import org.taktik.freehealth.middleware.dto.eattest.EattestAcknowledgeType
import org.taktik.freehealth.middleware.dto.eattest.SendAttestResultWithResponse
import org.taktik.freehealth.middleware.dto.mycarenet.CommonOutput
import org.taktik.freehealth.middleware.dto.mycarenet.MycarenetConversation
import org.taktik.freehealth.middleware.dto.mycarenet.MycarenetError
import org.taktik.freehealth.middleware.exception.MissingTokenException
import org.taktik.freehealth.middleware.exception.EmptyBusinessContentException
import org.taktik.freehealth.middleware.exception.UnreadableReplyException
import org.taktik.freehealth.middleware.exception.isEmptyBusinessContent
import org.taktik.freehealth.middleware.service.EattestV3Service
import org.taktik.freehealth.middleware.service.STSService
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.w3c.dom.NodeList
import java.io.ByteArrayInputStream
import java.io.StringWriter
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.*
import jakarta.xml.bind.JAXBContext
import javax.xml.namespace.NamespaceContext
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerException
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMResult
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import javax.xml.xpath.XPathConstants
import javax.xml.xpath.XPathFactory


@Service
class EattestV3ServiceImpl(private val stsService: STSService, private val keyDepotService: KeyDepotService) : EattestV3Service {
    private val log = LoggerFactory.getLogger(this.javaClass)

    /**
     * The qualities this domain writes, and the CD-HCPARTY each one becomes on the KMEHR hcparty nodes: every
     * individual quality the STS issues a token for (STSServiceImpl), none of them a default. The organisations
     * (medicalhouse, groupofnurses, officedoctors…) are left out on purpose: they author no attestation, and
     * hcpTypeFromSamlToken would fold them into persphysician. guardpost is the one organisation that signs.
     */
    private val HCPARTY_CODES = mapOf(
        "doctor" to "persphysician",
        "physiotherapist" to "persphysiotherapist",
        "dentist" to "persdentist",
        "nurse" to "persnurse",
        "midwife" to "persmidwife",
        "logopedist" to "perslogopedist",
        "dietician" to "persdietician",
        "podologist" to "perspodologist",
        "clinicalpsychologist" to "persclinicalpsychologist",
        "optician" to "persoptician",
        "guardpost" to "guardpost"
    )
    private val config = ConfigFactory.getConfigValidator(listOf())
    private val freehealthEattestService: org.taktik.connector.business.eattest.EattestService = org.taktik.connector.business.eattest.impl.EattestServiceImpl()
    private val eAttestErrors =
        ObjectMapper().readValue<Array<MycarenetError>>(
            this.javaClass.getResourceAsStream("/be/errors/eAttestErrors.json")!!
        ).associateBy({ it.uid }, { it })
    private val xPathFactory = XPathFactory.newInstance()

    fun NodeList.forEach(action: (Node) -> Unit) {
        (0 until this.length).asSequence().map { this.item(it) }.forEach { action(it) }
    }

    override fun cancelAttest(keystoreId: UUID,
        tokenId: UUID,
        hcpNihii: String,
        hcpSsin: String,
        hcpFirstName: String,
        hcpLastName: String,
        hcpCbe: String,
        hcpQuality: String?,
        traineeSupervisorSsin: String?,
        traineeSupervisorNihii: String?,
        traineeSupervisorFirstName: String?,
        traineeSupervisorLastName: String?,
        guardPostNihii: String?,
        guardPostSsin: String?,
        guardPostName: String?,
        passPhrase: String,
        patientSsin: String,
        patientFirstName: String,
        patientLastName: String,
        patientGender: String,
        referenceDate: Long?,
        eAttestRef: String,
        reason: String,
        attemptNbr: Int?,
        inputReference: String?): SendAttestResultWithResponse? {
        val samlToken =
            stsService.getSAMLToken(tokenId, keystoreId, passPhrase)
                ?: throw MissingTokenException("Cannot obtain token for Eattest operations")
        // Same rule as the send side; resolved before anything leaves, so a wrong quality is a 400, not a SAML fault.
        val derivedHcpQuality = resolveHcpQuality(hcpQuality, guardPostNihii, samlToken.quality)
        val keystore = stsService.getKeyStore(keystoreId, passPhrase)!!

        val credential = KeyStoreCredential(keystoreId, keystore, "authentication", passPhrase, samlToken.quality)
        val hokPrivateKeys = KeyManager.getDecryptionKeys(keystore, passPhrase.toCharArray())
        val crypto = CryptoFactory.getCrypto(credential, hokPrivateKeys)

        val detailId = "_" + IdGeneratorFactory.getIdGenerator("uuid").generateId()
        // MPTI eAttest V3 Duplicata v1.0, 4.1.2: "InputReference SC2 = InputReference SC1". With no argument
        // InputReference delegates to KmehrIdGenerator, which returns the clock to the second, so a resend can
        // never be recognised as a duplicate. InputReference(String) already existed; only the surface was missing.
        val inputReferenceValue = (inputReference?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { InputReference(it) } ?: InputReference()).inputReference
        val attribute = AttributeType().apply {
            key = "urn:be:cin:nippin:attemptNbr"
            value = attemptNbr ?: 1
        }

        // Belgian time, as MyCareNet judges request/date and ReferenceDate (EattestV3Clock).
        val now = EattestV3Clock.now()
        val requestAuthorNihii = if(derivedHcpQuality == "guardpost") guardPostNihii else hcpNihii

        return extractEtk(credential)?.let {
            val sendTransactionRequest =
                getEattestCancelSendTransactionRequest(
                    now,
                    hcpNihii,
                    hcpSsin,
                    hcpFirstName,
                    hcpLastName,
                    derivedHcpQuality,
                    patientSsin,
                    patientFirstName,
                    patientLastName,
                    patientGender,
                    traineeSupervisorNihii,
                    traineeSupervisorSsin,
                    traineeSupervisorFirstName,
                    traineeSupervisorLastName,
                    guardPostNihii,
                    guardPostSsin,
                    guardPostName,
                    eAttestRef,
                    reason,
                    referenceDate
                                                      )

            val kmehrMarshallHelper =
                MarshallerHelper(SendTransactionRequest::class.java, SendTransactionRequest::class.java)
            val requestXml = kmehrMarshallHelper.toXMLByteArray(sendTransactionRequest)

            val cancelAttestationRequest = CancelAttestationRequest().apply {
                val encryptedKnownContent = EncryptedKnownContent()
                encryptedKnownContent.replyToEtk = it.encoded
                val businessContent = BusinessContent().apply { id = detailId }
                encryptedKnownContent.businessContent = businessContent

                businessContent.value = requestXml
                log.debug("Request is: " + businessContent.value.toString(Charsets.UTF_8))
                val blob =
                    BlobBuilderFactory.getBlobBuilder("attest")
                        .build(
                            requestXml, //or a toxml of encryptedKnownContent + XADES !!!!
                            "none",
                            detailId,
                            "text/xml",
                            null as String?,
                            "3.0",
                            null
                        )
                blob.messageName = "E-ATTEST-CANCEL"

                val principal = SecurityContextHolder.getContext().authentication?.principal as? User
                val packageInfo = McnConfigUtil.retrievePackageInfo("attest", principal?.mcnLicense, principal?.mcnPassword, principal?.mcnPackageName)

                this.commonInput = CommonInputType().apply {
                    request =
                        be.fgov.ehealth.mycarenet.commons.core.v4.RequestType()
                            .apply { isIsTest = config.getProperty("endpoint.genins")?.contains("-acpt") ?: false }
                    this.inputReference = inputReferenceValue
                    this.attribute.add(attribute)
                    origin = OriginType().apply {
                        `package` = PackageType().apply {
                            license = LicenseType().apply {
                                username = packageInfo.userName
                                password = packageInfo.password
                            }
                            name = ValueRefString().apply { value = packageInfo.packageName }
                        }

                        careProvider = CareProviderType().apply {
                            if (derivedHcpQuality == "guardpost") {
                                nihii =
                                    NihiiType().apply {
                                        quality = "guardpost"; value =
                                        ValueRefString().apply { value = requestAuthorNihii!!.padEnd(11, '0') }
                                    }

                                guardPostNihii?.let {
                                    organization = IdType().apply {
                                        name = ValueRefString().apply { value = guardPostName }
                                        nihii = NihiiType().apply {
                                            quality = "guardpost"; value =
                                            ValueRefString().apply { value = requestAuthorNihii!!.padEnd(11, '0') }
                                        }
                                    }
                                }
                            } else {
                                nihii =
                                    NihiiType().apply {
                                        quality = derivedHcpQuality; value =
                                        ValueRefString().apply { value = hcpNihii }
                                    }
                                physicalPerson = IdType().apply {
                                    name = ValueRefString().apply { value = "$hcpFirstName $hcpLastName" }
                                    ssin = ValueRefString().apply { value = hcpSsin }
                                    nihii =
                                        NihiiType().apply {
                                            quality = derivedHcpQuality; value =
                                            ValueRefString().apply { value = hcpNihii.padEnd(11, '0') }
                                        }
                                }
                            }
                        }
                    }
                }
                this.id = IdGeneratorFactory.getIdGenerator("xsid").generateId()
                this.issueInstant = DateTime()
                this.detail = BlobMapper.mapBlobTypefromBlob(blob)
                this.xades = BlobUtil.generateXades(credential, this.detail, "eattest")
            }

            val cancelAttestationResponse = withTransactionRequest({ MarshallerHelper(SendTransactionRequest::class.java, SendTransactionRequest::class.java).toXMLByteArray(sendTransactionRequest).toString(Charsets.UTF_8) }) {
                freehealthEattestService.cancelAttestion(samlToken, cancelAttestationRequest)
            }
            val blobType = cancelAttestationResponse.`return`.detail
            val blob = BlobMapper.mapBlobfromBlobType(blobType)

            val xades = cancelAttestationResponse.`return`.xadesT

            if (isEmptyBusinessContent(blob.content)) {
                val output = cancelAttestationResponse.`return`?.commonOutput
                throw EmptyBusinessContentException(
                    "eAttest v3 cancel", output?.inputReference, output?.nipReference,
                    MycarenetConversation().apply {
                        this.transactionRequest = MarshallerHelper(SendTransactionRequest::class.java, SendTransactionRequest::class.java).toXMLByteArray(sendTransactionRequest).toString(Charsets.UTF_8)
                        cancelAttestationResponse?.soapResponse?.writeTo(this.soapResponseOutputStream())
                        cancelAttestationResponse?.soapRequest?.writeTo(this.soapRequestOutputStream())
                    }
                )
            }

            // A non-empty reply JAXB cannot read is named, with the conversation, like the empty one above.
            val sendTransactionResponse = try { try {
                val signatureVerificationResult = xades?.let {
                    val builder =
                        SignatureBuilderFactory.getSignatureBuilder(AdvancedElectronicSignatureEnumeration.XAdES_T)
                    val options = mapOf("followNestedManifest" to true)
                    builder.verify(this.appendRequestToDataToVerify(cancelAttestationResponse, cancelAttestationRequest), it.value, options)
                } ?: SignatureVerificationResult().apply {
                    errors.add(SignatureVerificationError.SIGNATURE_NOT_PRESENT)
                }

                MarshallerHelper(
                    SendTransactionResponse::class.java,
                    SendTransactionResponse::class.java
                                ).toObject(blob.content)
            } catch(ex: UnsealConnectorException) {
                MarshallerHelper(
                    SendTransactionResponse::class.java,
                    SendTransactionResponse::class.java
                                ).toObject(blob.content)
            } } catch (ex: MarshallingException) {
                val output = cancelAttestationResponse.`return`?.commonOutput
                throw UnreadableReplyException(
                    "eAttest v3 cancel", output?.inputReference, output?.nipReference,
                    MycarenetConversation().apply {
                        this.transactionRequest = MarshallerHelper(SendTransactionRequest::class.java, SendTransactionRequest::class.java).toXMLByteArray(sendTransactionRequest).toString(Charsets.UTF_8)
                        cancelAttestationResponse?.soapResponse?.writeTo(this.soapResponseOutputStream())
                        cancelAttestationResponse?.soapRequest?.writeTo(this.soapRequestOutputStream())
                    },
                    ex
                )
            }

            val errors = errorsOf(sendTransactionResponse.acknowledge.errors, requestXml)
            val commonOutput = cancelAttestationResponse.`return`.commonOutput
            sendTransactionResponse?.kmehrmessage?.folders?.firstOrNull()?.let { folder ->
                SendAttestResultWithResponse(
                    acknowledge = EattestAcknowledgeType(
                        iscomplete = sendTransactionResponse.acknowledge.isIscomplete,
                        errors = errors
                                                        ),
                    xades = xades?.value,
                    commonOutput = CommonOutput(commonOutput?.inputReference, commonOutput?.nipReference, commonOutput?.outputReference),
                    mycarenetConversation = MycarenetConversation().apply {
                        this.transactionResponse = MarshallerHelper(SendTransactionResponse::class.java, SendTransactionResponse::class.java).toXMLByteArray(sendTransactionResponse).toString(Charsets.UTF_8)
                        this.transactionRequest = MarshallerHelper(SendTransactionRequest::class.java, SendTransactionRequest::class.java).toXMLByteArray(sendTransactionRequest).toString(Charsets.UTF_8)
                        cancelAttestationResponse?.soapResponse?.writeTo(this.soapResponseOutputStream())
                        cancelAttestationResponse?.soapRequest?.writeTo(this.soapRequestOutputStream())
                    },
                    kmehrMessage = blob.content,
                    timestamp = now.toString("yyyyMMddHHmmss")
                                            )
            } ?: SendAttestResultWithResponse(
                acknowledge = EattestAcknowledgeType(
                    iscomplete = sendTransactionResponse.acknowledge.isIscomplete,
                    errors = errors
                                                    ),
                xades = xades?.value,
                mycarenetConversation = MycarenetConversation().apply {
                    this.transactionResponse = MarshallerHelper(SendTransactionResponse::class.java, SendTransactionResponse::class.java).toXMLByteArray(sendTransactionResponse).toString(Charsets.UTF_8)
                    this.transactionRequest = MarshallerHelper(SendTransactionRequest::class.java, SendTransactionRequest::class.java).toXMLByteArray(sendTransactionRequest).toString(Charsets.UTF_8)
                    cancelAttestationResponse?.soapResponse?.writeTo(this.soapResponseOutputStream())
                    cancelAttestationResponse?.soapRequest?.writeTo(this.soapRequestOutputStream())
                },
                kmehrMessage = blob.content,
                timestamp = now.toString("yyyyMMddHHmmss")
                                             )
        }    }

    override fun sendAttestV3(
        keystoreId: UUID,
        tokenId: UUID,
        hcpNihii: String,
        hcpSsin: String,
        hcpFirstName: String,
        hcpLastName: String,
        hcpCbe: String,
        hcpQuality: String?,
        treatmentReason: String?,
        traineeSupervisorSsin: String?,
        traineeSupervisorNihii: String?,
        traineeSupervisorFirstName: String?,
        traineeSupervisorLastName: String?,
        guardPostNihii: String?,
        guardPostSsin: String?,
        guardPostName: String?,
        passPhrase: String,
        patientSsin: String,
        patientFirstName: String,
        patientLastName: String,
        patientGender: String,
        isPatientRcam: Boolean,
        referenceDate: Long?,
        attemptNbr: Int?,
        decisionReference: String?,
        inputReference: String?,
        attest: Eattest): SendAttestResultWithResponse? {

        val samlToken =
            stsService.getSAMLToken(tokenId, keystoreId, passPhrase)
                ?: throw MissingTokenException("Cannot obtain token for Eattest operations")
        // No quality supplied: the one the token was requested with, never a guessed profession.
        val derivedHcpQuality = resolveHcpQuality(hcpQuality, guardPostNihii, samlToken.quality)
        val keystore = stsService.getKeyStore(keystoreId, passPhrase)!!

        val credential = KeyStoreCredential(keystoreId, keystore, "authentication", passPhrase, samlToken.quality)
        val hokPrivateKeys = KeyManager.getDecryptionKeys(keystore, passPhrase.toCharArray())
        val crypto = CryptoFactory.getCrypto(credential, hokPrivateKeys)

        val detailId = "_" + IdGeneratorFactory.getIdGenerator("uuid").generateId()
        // MPTI eAttest V3 Duplicata v1.0, 4.1.2: "InputReference SC2 = InputReference SC1". With no argument
        // InputReference delegates to KmehrIdGenerator, which returns the clock to the second, so a resend can
        // never be recognised as a duplicate. InputReference(String) already existed; only the surface was missing.
        val inputReferenceValue = (inputReference?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { InputReference(it) } ?: InputReference()).inputReference
        val attribute = AttributeType().apply {
            key = "urn:be:cin:nippin:attemptNbr"
            value = attemptNbr ?: 1
        }

        // Belgian time, as MyCareNet judges request/date and ReferenceDate (EattestV3Clock).
        val now = EattestV3Clock.now()
        // ReferenceDate follows request/date (the `date` parameter, else now): a duplicate that crosses midnight
        // must not put the two on different days (CE 155). See EattestV3Clock.routingReferenceDate.
        val refDateTime = EattestV3Clock.routingReferenceDate(referenceDate, now)
        val requestAuthorNihii = if(derivedHcpQuality == "guardpost") guardPostNihii else hcpNihii

        return extractEtk(credential)?.let {
            val sendTransactionRequest =
                getEattestCreateV3SendTransactionRequest(
                    now,
                    hcpNihii,
                    hcpSsin,
                    hcpFirstName,
                    hcpLastName,
                    hcpCbe,
                    derivedHcpQuality,
                    patientSsin,
                    patientFirstName,
                    patientLastName,
                    patientGender,
                    treatmentReason,
                    traineeSupervisorNihii,
                    traineeSupervisorSsin,
                    traineeSupervisorFirstName,
                    traineeSupervisorLastName,
                    guardPostNihii,
                    guardPostSsin,
                    guardPostName,
                    attest,
                    referenceDate,
                    decisionReference
                                                        )
            val kmehrMarshallHelper =
                MarshallerHelper(SendTransactionRequest::class.java, SendTransactionRequest::class.java)
            val requestXml = kmehrMarshallHelper.toXMLByteArray(sendTransactionRequest)
            val sendAttestationRequest = be.fgov.ehealth.mycarenet.attest.protocol.v3.SendAttestationRequest().apply {
                val encryptedKnownContent = EncryptedKnownContent()
                encryptedKnownContent.replyToEtk = it.encoded
                val businessContent = BusinessContent().apply { id = detailId }
                encryptedKnownContent.businessContent = businessContent

                businessContent.value = requestXml
                log.debug("Request is: " + businessContent.value.toString(Charsets.UTF_8))
                val xmlByteArray = handleEncryption(encryptedKnownContent, credential, crypto, detailId)

                val blob =
                    BlobBuilderFactory.getBlobBuilder("attest")
                        .build(
                            xmlByteArray,
                            "none",
                            detailId,
                            "text/xml",
                            null as String?,
                            "3.0",
                            "encryptedForKnownBED"
                              )
                blob.messageName = "E-ATTEST"

                val principal = SecurityContextHolder.getContext().authentication?.principal as? User
                val packageInfo = McnConfigUtil.retrievePackageInfo("attest", principal?.mcnLicense, principal?.mcnPassword, principal?.mcnPackageName)

                this.commonInput = CommonInputType().apply {
                    request =
                        be.fgov.ehealth.mycarenet.commons.core.v4.RequestType()
                            .apply { isIsTest = config.getProperty("endpoint.genins")?.contains("-acpt") ?: false }
                    this.inputReference = inputReferenceValue
                    this.attribute.add(attribute)
                    origin = OriginType().apply {
                        `package` = PackageType().apply {
                            license = LicenseType().apply {
                                username = packageInfo.userName
                                password = packageInfo.password
                            }
                            name = ValueRefString().apply { value = packageInfo.packageName }
                        }
                        careProvider = CareProviderType().apply {
                            if (derivedHcpQuality == "guardpost") {
                                nihii =
                                    NihiiType().apply {
                                        quality = "guardpost"; value =
                                        ValueRefString().apply { value = requestAuthorNihii!!.padEnd(11, '0') }
                                    }

                                guardPostNihii?.let {
                                    organization = IdType().apply {
                                        name = ValueRefString().apply { value = guardPostName }
                                        nihii = NihiiType().apply {
                                            quality = "guardpost"; value =
                                            ValueRefString().apply { value = requestAuthorNihii!!.padEnd(11, '0') }
                                        }
                                    }
                                }
                            } else {
                                nihii =
                                    NihiiType().apply {
                                        quality = derivedHcpQuality; value =
                                        ValueRefString().apply { value = hcpNihii }
                                    }
                                physicalPerson = IdType().apply {
                                    name = ValueRefString().apply { value = "$hcpFirstName $hcpLastName" }
                                    ssin = ValueRefString().apply { value = hcpSsin }
                                    nihii =
                                        NihiiType().apply {
                                            quality = derivedHcpQuality; value =
                                            ValueRefString().apply { value = hcpNihii.padEnd(11, '0') }
                                        }
                                }
                            }
                        }
                    }
                }
                this.id = IdGeneratorFactory.getIdGenerator("xsid").generateId()
                this.issueInstant = DateTime()
                this.routing = RoutingType().apply {
                    careReceiver = CareReceiverIdType().apply {
                        ssin = patientSsin
                        if(isPatientRcam){
                            mutuality = "rcam"
                        }
                    }
                    this.referenceDate = refDateTime
                }
                this.detail = BlobMapper.mapBlobTypefromBlob(blob)
            }

            val sendAttestationResponse = withTransactionRequest({ MarshallerHelper(SendTransactionRequest::class.java, SendTransactionRequest::class.java).toXMLByteArray(sendTransactionRequest).toString(Charsets.UTF_8) }) {
                freehealthEattestService.sendAttestion(samlToken, sendAttestationRequest)
            }

            val transactionRequestXml = MarshallerHelper(SendTransactionRequest::class.java, SendTransactionRequest::class.java).toXMLByteArray(sendTransactionRequest).toString(Charsets.UTF_8)
            val output = sendAttestationResponse.`return`?.commonOutput
            val conversationWith = { decrypted: ByteArray? ->
                MycarenetConversation().apply {
                    this.transactionRequest = transactionRequestXml
                    this.transactionResponse = decrypted?.toString(Charsets.UTF_8)
                    sendAttestationResponse?.soapResponse?.writeTo(this.soapResponseOutputStream())
                    sendAttestationResponse?.soapRequest?.writeTo(this.soapRequestOutputStream())
                }
            }
            // An insurer may answer with nothing inside (OA 900 on acceptance, 12/11/2026), or with something the
            // connector cannot read: name each, with the conversation, instead of a bare 500 from JAXB or the unsealer.
            val reply = EattestV3SendReplyReader(
                unseal = { crypto.unseal(Crypto.SigningPolicySelector.WITHOUT_NON_REPUDIATION, it).contentAsByte },
                verifyInnerXades = { unsealed, xades ->
                    SignatureBuilderFactory.getSignatureBuilder(AdvancedElectronicSignatureEnumeration.XAdES)
                        .verify(unsealed, xades, emptyMap<String, Any>())
                },
                // A detail in clear (HR-Rail, 14/11/2026) is signed, if at all, by the envelope's Xades-T, which
                // cancelAttest already verifies this way. A verification that throws must not lose the refusal
                // the detail carries: it is reported as not verified, the reply is still read.
                verifyEnvelopeXadesT = { xadesT ->
                    try {
                        SignatureBuilderFactory.getSignatureBuilder(AdvancedElectronicSignatureEnumeration.XAdES_T)
                            .verify(this.appendRequestToDataToVerify(sendAttestationResponse, sendAttestationRequest), xadesT, mapOf("followNestedManifest" to true))
                    } catch (e: Exception) {
                        log.warn("eattestv3: the Xades-T of a cleartext send reply could not be verified", e)
                        SignatureVerificationResult().apply { errors.add(SignatureVerificationError.SIGNATURE_COULD_NOT_BE_VERIFIED) }
                    }
                },
                emptyReply = { decrypted ->
                    EmptyBusinessContentException("eAttest v3 send", output?.inputReference, output?.nipReference, conversationWith(decrypted))
                },
                unreadableReply = { cause, decrypted ->
                    UnreadableReplyException("eAttest v3 send", output?.inputReference, output?.nipReference, conversationWith(decrypted), cause)
                }
            ).read(sendAttestationResponse.`return`?.detail, sendAttestationResponse.`return`?.xadesT?.value)

            sendAttestResultOf(reply, requestXml, transactionRequestXml, output, now.toString("yyyyMMddHHmmss")) {
                sendAttestationResponse?.soapResponse?.writeTo(it.soapResponseOutputStream())
                sendAttestationResponse?.soapRequest?.writeTo(it.soapRequestOutputStream())
            }
        }

    }

    /**
     * What a send reply becomes for the caller, whichever way its detail was read ([EattestV3SendReplyReader]). The
     * acknowledgement errors are rendered against our own request ([errorsOf]), so a refusal reaches the caller as a
     * refusal. ⚠️ Without a folder (a refusal usually has none) `commonOutput` is left out — as it always was; kept
     * as is, not decided here.
     */
    internal fun sendAttestResultOf(
        reply: EattestV3SendReply,
        requestXml: ByteArray,
        transactionRequestXml: String,
        commonOutput: CommonOutputType?,
        timestamp: String,
        writeSoap: (MycarenetConversation) -> Unit = {}
    ): SendAttestResultWithResponse {
        val sendTransactionResponse = reply.sendTransactionResponse
        val errors = errorsOf(sendTransactionResponse.acknowledge.errors, requestXml)
        val acknowledge = EattestAcknowledgeType(iscomplete = sendTransactionResponse.acknowledge.isIscomplete, errors = errors)
        val conversation = {
            MycarenetConversation().apply {
                this.transactionResponse = MarshallerHelper(SendTransactionResponse::class.java, SendTransactionResponse::class.java).toXMLByteArray(sendTransactionResponse).toString(Charsets.UTF_8)
                this.transactionRequest = transactionRequestXml
                writeSoap(this)
            }
        }
        return sendTransactionResponse.kmehrmessage?.folders?.firstOrNull()?.let { folder ->
            SendAttestResultWithResponse(
                acknowledge = acknowledge,
                invoicingNumber = folder.transactions.find { it.cds.any { it.s == CD_TRANSACTION_MYCARENET && it.value == "cga" } }?.let {
                    it.item.find { it.cds.any { it.s == CD_ITEM_MYCARENET && it.value == "invoicingnumber" } }
                        ?.contents?.firstOrNull()?.texts?.firstOrNull()?.value
                },
                attest = Eattest(codes = folder.transactions?.filter { it.cds.any { it.s == CD_TRANSACTION_MYCARENET && it.value == "cgd" } }?.map { t ->
                    Eattest.EattestCode(
                        riziv = t.item.find { it.cds.any { it.s == CD_ITEM && it.value == "claim" } }?.contents?.mapNotNull { it.cds?.find { it.s == CD_NIHDI }?.value }?.firstOrNull(),
                        fee = t.item.find { it.cds.any { it.s == CD_ITEM_MYCARENET && it.value == "fee" } }?.cost?.decimal?.toDouble()
                                       )
                } ?: listOf()),
                xades = reply.xades,
                commonOutput = CommonOutput(commonOutput?.inputReference, commonOutput?.nipReference, commonOutput?.outputReference),
                mycarenetConversation = conversation(),
                kmehrMessage = reply.kmehrMessage,
                timestamp = timestamp
                                        )
        } ?: SendAttestResultWithResponse(
            acknowledge = acknowledge,
            xades = reply.xades,
            mycarenetConversation = conversation(),
            kmehrMessage = reply.kmehrMessage,
            timestamp = timestamp
                                         )
    }

    @Throws(TechnicalConnectorException::class)
    private fun appendRequestToDataToVerify(dataToVerify: Any, request: Any): ByteArray? {
        val explodedDoc = ConnectorXmlUtils.toDocument(dataToVerify)
        val firstDocImportedNode =
            explodedDoc.importNode(ConnectorXmlUtils.toElement(ConnectorXmlUtils.toByteArray(request)), true)
        ConnectorXmlUtils.getFirstChildElement(explodedDoc).appendChild(firstDocImportedNode)
        return ConnectorXmlUtils.toByteArray(explodedDoc as Node)
    }

    private fun getEattestCreateV3SendTransactionRequest(
        now: DateTime,
        hcpNihii: String,
        hcpSsin: String?,
        hcpFirstName: String,
        hcpLastName: String,
        hcpCbe: String,
        hcpQuality: String,
        patientSsin: String,
        patientFirstName: String,
        patientLastName: String,
        patientGender: String,
        treatmentReason: String?,
        traineeSupervisorNihii: String?,
        traineeSupervisorSsin: String?,
        traineeSupervisorFirstName: String?,
        traineeSupervisorLastName: String?,
        guardPostNihii: String?,
        guardPostSsin: String?,
        guardPostName: String?,
        attest: Eattest,
        referenceDate: Long?,
        decisionReference: String?) : SendTransactionRequest {

        // Before anything is built, so a 400 still means nothing left (CLAUDE.md, "Status codes").
        attest.codes.forEachIndexed { i, code ->
            code.patientPaid?.let {
                require(it.signum() >= 0 && it.stripTrailingZeros().scale() <= 2) {
                    "attest.codes[$i].patientPaid must be a non-negative amount with at most two decimals"
                }
            }
        }

        val refDateTime = dateTime(referenceDate) ?: now
        val theDayBeforeRefDate = refDateTime.plusDays(-1)

        val requestAuthorNihii = if(hcpQuality == "guardpost") guardPostNihii else hcpNihii
        val requestAuthorSsin = if(hcpQuality == "guardpost") guardPostSsin else hcpSsin
        val requestAuthorCdHcParty = getRequestAuthorCdHcParty(hcpQuality);

        return SendTransactionRequest().apply {
            messageProtocoleSchemaVersion = BigDecimal("1.34")
            request = RequestType().apply {
                id =
                    IDKMEHR().apply {
                        s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value = requestAuthorNihii!!.padEnd(11, '0') + "." +
                        refDateTime.toString("yyyyMMddHHmmss")
                    }
                author = AuthorType().apply {
                    hcparties.add(HcpartyType().apply {
                        ids.add(IDHCPARTY().apply { s = IDHCPARTYschemes.ID_HCPARTY; sv = "1.0"; value = requestAuthorNihii!!.padEnd(11, '0') })
                        ids.add(IDHCPARTY().apply { s = IDHCPARTYschemes.INSS; sv = "1.0"; value = requestAuthorSsin })
                        cds.add(CDHCPARTY().apply {
                            s = CDHCPARTYschemes.CD_HCPARTY; sv = "1.16"; value =
                            requestAuthorCdHcParty
                        })
                        if (hcpQuality == "guardpost") {
                            name = guardPostName
                        } else {
                            firstname = hcpFirstName
                            familyname = hcpLastName
                        }
                    })
                }
                date = refDateTime; time = refDateTime
            }

            kmehrmessage = Kmehrmessage().apply {
                header = HeaderType().apply {
                    standard =
                        StandardType().apply {
                            cd =
                                CDSTANDARD().apply { s = "CD-STANDARD"; sv = "1.35"; value = "20210120" }
                        }
                    ids.add(IDKMEHR().apply { s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value = "1" })
                    date = refDateTime; time = refDateTime
                    sender = SenderType().apply {
                        hcparties.add(HcpartyType().apply {
                            ids.add(IDHCPARTY().apply {
                                s = IDHCPARTYschemes.ID_HCPARTY; sv = "1.0"; value =
                                requestAuthorNihii!!.padEnd(11, '0')
                            })
                            ids.add(IDHCPARTY().apply { s = IDHCPARTYschemes.INSS; sv = "1.0"; value = requestAuthorSsin })
                            cds.add(CDHCPARTY().apply {
                                s = CDHCPARTYschemes.CD_HCPARTY; sv = "1.16"; value =
                                requestAuthorCdHcParty
                            })
                            if (hcpQuality == "guardpost") {
                                name = guardPostName
                            } else {
                                firstname = hcpFirstName
                                familyname = hcpLastName
                            }
                        })
                    }
                    recipients.add(RecipientType().apply {
                        hcparties.add(HcpartyType().apply {
                            cds.add(CDHCPARTY().apply {
                                s = CDHCPARTYschemes.CD_HCPARTY; sv = "1.16"; value =
                                "application"
                            })
                            name = "mycarenet"
                        })
                    })
                }
                folders.add(FolderType().apply {
                    var trnsId = 1

                    ids.add(IDKMEHR().apply { s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value = "1" })
                    patient = PersonType().apply {
                        ids.add(IDPATIENT().apply {
                            s = IDPATIENTschemes.ID_PATIENT; sv = "1.0"; value =
                            patientSsin
                        })
                        firstnames.add(patientFirstName)
                        familyname = patientLastName
                        sex =
                            SexType().apply {
                                cd =
                                    CDSEX().apply {
                                        s = "CD-SEX"; sv = "1.1"; value = try {
                                        CDSEXvalues.fromValue(patientGender)
                                    } catch (e: Exception) {
                                        CDSEXvalues.UNKNOWN
                                    }
                                    }
                            }
                    }
                    transactions.addAll(listOf(TransactionType().apply {
                        var itemId = 1
                        val supervisor = AuthorType().apply {
                            hcparties.add(HcpartyType().apply {
                                ids.add(IDHCPARTY().apply {
                                    s = IDHCPARTYschemes.ID_HCPARTY; sv = "1.0"; value =
                                    traineeSupervisorNihii
                                })
                                ids.add(IDHCPARTY().apply {
                                    s = IDHCPARTYschemes.INSS; sv = "1.0"; value =
                                    traineeSupervisorSsin
                                })
                                cds.add(CDHCPARTY().apply {
                                    s = CDHCPARTYschemes.CD_HCPARTY; sv = "1.16"; value =
                                    if(requestAuthorCdHcParty == "guardpost") "persphysician" else requestAuthorCdHcParty
                                })
                                firstname = traineeSupervisorFirstName
                                familyname = traineeSupervisorLastName
                            })
                        }
                        val author = AuthorType().apply {
                            hcparties.add(HcpartyType().apply {
                                ids.add(IDHCPARTY().apply {
                                    s = IDHCPARTYschemes.ID_HCPARTY; sv = "1.0"; value =
                                    hcpNihii
                                })
                                ids.add(IDHCPARTY().apply {
                                    s = IDHCPARTYschemes.INSS; sv = "1.0"; value =
                                    hcpSsin
                                })
                                cds.add(CDHCPARTY().apply {
                                    s = CDHCPARTYschemes.CD_HCPARTY; sv = "1.16"; value =
                                    if(requestAuthorCdHcParty == "guardpost") "persphysician" else requestAuthorCdHcParty
                                })
                                firstname = hcpFirstName
                                familyname = hcpLastName
                            })
                        }

                        ids.add(IDKMEHR().apply {
                            s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value =
                            (trnsId++).toString()
                        })
                        cds.add(CDTRANSACTION().apply { s = CD_TRANSACTION_MYCARENET; sv = "1.5"; value = "cga" })
                        date = refDateTime; time = refDateTime
                        traineeSupervisorNihii?.let {
                            this.author = supervisor
                        } ?: run {
                            this.author = author
                        }
                        isIscomplete = true
                        isIsvalidated = true
                        item.addAll(listOf(ItemType().apply {
                            ids.add(IDKMEHR().apply {
                                s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value =
                                (itemId++).toString()
                            })
                            cds.add(CDITEM().apply {
                                s = CD_ITEM_MYCARENET; sv = "1.6"; value =
                                "patientpaid"
                            })
                            cost = CostType().apply {
                                // The sum of the CGD amounts, never a figure of its own: CE 264 rejects any gap.
                                decimal = attest.codes.fold(BigDecimal.ZERO.setScale(2)) { total, code -> total + patientPaidOf(code) }
                                unit = UnitType().apply {
                                    cd =
                                        CDUNIT().apply {
                                            s = CDUNITschemes.CD_CURRENCY; sv = "1.0"; value =
                                            "EUR"
                                        }
                                }
                            }
                        },
                        // Absent unless a code states one: FR-KLAY-EAT3-ALL v03r04 makes the zone mandatory for the
                        // physician sectors only (they state 0.0), "n'est pas présente" for the others. The total stays
                        // the sum of the CGD supplements (CE 265).
                        attest.codes.takeIf { codes -> codes.any { it.doctorSupplement != null } }?.sumBy {
                           Math.round((it.doctorSupplement ?: 0.0) * 100)
                               .toInt()
                        }?.let {
                           ItemType().apply {
                               ids.add(IDKMEHR().apply {
                                   s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value =
                                   (itemId++).toString()
                               })
                               cds.add(CDITEM().apply {
                                   s = CD_ITEM_MYCARENET; sv = "1.6"; value =
                                   "supplement"
                               })
                               cost = CostType().apply {
                                   decimal =
                                       BigDecimal.valueOf(it.toLong()).divide(BigDecimal("100")).setScale(2, RoundingMode.CEILING)
                                   unit = UnitType().apply {
                                       cd =
                                           CDUNIT().apply {
                                               s = CDUNITschemes.CD_CURRENCY; sv =
                                               "1.0"; value = "EUR"
                                           }
                                   }
                               }
                           }
                        },
                        ItemType().apply {
                           ids.add(IDKMEHR().apply {
                               s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value =
                               (itemId++).toString()
                           })
                           cds.add(CDITEM().apply {
                               s = CD_ITEM_MYCARENET; sv = "1.6"; value =
                               "paymentreceivingparty"
                           })
                           contents.add(ContentType().apply {
                               ids.add(IDKMEHR().apply {
                                   s =
                                       IDKMEHRschemes.ID_CBE; sv = "1.0"; value = hcpCbe
                               })
                           })
                        },

                        treatmentReason?.let { ItemType().apply {
                            ids.add(IDKMEHR().apply {
                                s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value =
                                (itemId++).toString()
                            })
                            cds.add(CDITEM().apply {
                                s = CD_ITEM_MYCARENET; sv = "1.6"; value =
                                "treatmentreason"
                            })
                            contents.add(ContentType().apply {
                                cds.add(CDCONTENT().apply {
                                    s = CDCONTENTschemes.LOCAL; sv = "1.0"; sl = "NIHDI-TREATMENT-REASON"; value = treatmentReason;
                                })
                            })
                        } }
                            ).filterNotNull())
                    }).plus(attest.codes.map { code ->
                        val author = HcpartyType().apply {
                            ids.add(IDHCPARTY().apply {
                                s = IDHCPARTYschemes.ID_HCPARTY; sv = "1.0"; value =
                                hcpNihii.padEnd(11, '0')
                            })
                            ids.add(IDHCPARTY().apply {
                                s = IDHCPARTYschemes.INSS; sv = "1.0"; value =
                                hcpSsin
                            })
                            cds.add(CDHCPARTY().apply {
                                s = CDHCPARTYschemes.CD_HCPARTY; sv =
                                "1.16"; value =  if(requestAuthorCdHcParty == "guardpost") "persphysician" else requestAuthorCdHcParty
                            })
                            firstname = hcpFirstName
                            familyname = hcpLastName
                        }

                        val supervisor = HcpartyType().apply {
                            ids.add(IDHCPARTY().apply {
                                s = IDHCPARTYschemes.ID_HCPARTY; sv = "1.0"; value =
                                traineeSupervisorNihii
                            })
                            ids.add(IDHCPARTY().apply {
                                s = IDHCPARTYschemes.INSS; sv = "1.0"; value =
                                traineeSupervisorSsin
                            })
                            cds.add(CDHCPARTY().apply {
                                s = CDHCPARTYschemes.CD_HCPARTY; sv =
                                "1.16"; value =  if(requestAuthorCdHcParty == "guardpost") "persphysician" else requestAuthorCdHcParty
                            })
                            firstname = traineeSupervisorFirstName
                            familyname = traineeSupervisorLastName
                        }

                        TransactionType().apply {
                            ids.add(IDKMEHR().apply {
                                s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value =
                                (trnsId++).toString()
                            })
                            cds.add(CDTRANSACTION().apply {
                                s = CD_TRANSACTION_MYCARENET; sv = "1.5"; value =
                                "cgd"
                            })
                            date = refDateTime; time = refDateTime
                            this.author = AuthorType().apply {
                                if (traineeSupervisorNihii != null) {
                                    hcparties.add(supervisor)
                                } else {
                                    hcparties.add(author)
                                }
                            }
                            isIscomplete = true
                            isIsvalidated = true

                            var itemId = 1

                            item.addAll(listOf(ItemType().apply {
                                ids.add(IDKMEHR().apply {
                                    s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value =
                                    (itemId++).toString()
                                })
                                cds.add(CDITEM().apply { s = CD_ITEM; sv = "1.11"; value = "claim" })
                                contents.addAll(listOf(
                                    ContentType().apply {
                                        cds.add(CDCONTENT().apply {
                                            s = CD_NIHDI; sv =
                                            "1.0"; value = code.riziv
                                        })
                                    },
                                    ContentType().apply {
                                        cds.add(CDCONTENT().apply {
                                            s =
                                                CDCONTENTschemes.LOCAL; sv = "1.0"; sl =
                                            "NIHDI-CLAIM-NORM"; value = code.norm.toString()
                                        })
                                    },
                                    code.relativeService?.let {
                                        ContentType().apply {
                                            cds.add(CDCONTENT().apply {
                                                s =
                                                    CD_NIHDI_RELATEDSERVICE; sv = "1.0"; value =
                                                code.relativeService
                                            })
                                        }
                                    },
                                    code.side?.let {
                                        ContentType().apply {
                                            cds.add(CDCONTENT().apply {
                                                s = CDCONTENTschemes.LOCAL;
                                                sv = "1.0";
                                                sl = "NIHDI-TREATED-LIMB";
                                                value = code.side!!.code.toString();
                                            })
                                        }
                                    },
                                    code.justification?.let {
                                        ContentType().apply {
                                            cds.add(CDCONTENT().apply {
                                                s = LOCAL; sl = "NIHDI-CLAIM-EXEMPTION"; sv = "1.0"; value = it
                                            })
                                        }
                                    }).filterNotNull())
                                quantity = QuantityType().apply { decimal = BigDecimal(code.quantity) }
                            }, ItemType().apply {
                                ids.add(IDKMEHR().apply {
                                    s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value =
                                    (itemId++).toString()
                                })
                                cds.add(CDITEM().apply { s = CD_ITEM; sv = "1.11"; value = "encounterdatetime" })
                                contents.add(ContentType().apply { date = dateTime(code.date) ?: refDateTime })
                            }, ItemType().apply {
                                ids.add(IDKMEHR().apply {
                                    s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value =
                                    (itemId++).toString()
                                })
                                cds.add(CDITEM().apply {
                                    s = CD_ITEM_MYCARENET; sv = "1.6"; value =
                                    "patientpaid"
                                })
                                cost = CostType().apply {
                                    decimal = patientPaidOf(code)
                                    unit = UnitType().apply {
                                        cd =
                                            CDUNIT().apply {
                                                s = CDUNITschemes.CD_CURRENCY; sv = "1.0"; value =
                                                "EUR"
                                            }
                                    }
                                }
                            }, code.doctorSupplement?.let { doctorSupplement -> ItemType().apply {
                                // Absent when the code states none — see the CGA's supplement above.
                                ids.add(IDKMEHR().apply {
                                    s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value =
                                    (itemId++).toString()
                                })
                                cds.add(CDITEM().apply {
                                    s = CD_ITEM_MYCARENET; sv = "1.6"; value =
                                    "supplement"
                                })
                                cost = CostType().apply {
                                    decimal =
                                        BigDecimal.valueOf(doctorSupplement).setScale(2, RoundingMode.CEILING)
                                    unit = UnitType().apply {
                                        cd =
                                            CDUNIT().apply {
                                                s = CDUNITschemes.CD_CURRENCY; sv = "1.0"; value =
                                                "EUR"
                                            }
                                    }
                                }
                            } },decisionReference?.let {
                                ItemType().apply {
                                    ids.add(IDKMEHR().apply {
                                        s = IDKMEHRschemes.ID_KMEHR; sv = "1.0";
                                        value = (itemId++).toString()
                                    })
                                    cds.add(CDITEM().apply { s = CD_ITEM_MYCARENET; sv = "1.6"; value = "decisionreference" })
                                    contents.add(ContentType().apply {
                                        ids.add(IDKMEHR().apply {
                                            s = IDKMEHRschemes.LOCAL
                                            sv = "1.0"
                                            sl = "OAreferencesystemname"
                                            value = decisionReference
                                        })
                                    })
                                }
                            }, code.location?.let { loc ->
                                ItemType().apply {
                                    ids.add(IDKMEHR().apply {
                                        s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value =
                                        (itemId++).toString()
                                    })
                                    cds.add(CDITEM().apply {
                                        s = CD_ITEM; sv = "1.11"; value =
                                        "encounterlocation"
                                    })
                                    contents.addAll(listOf(ContentType().apply {
                                        hcparty = HcpartyType().apply {
                                            ids.add(IDHCPARTY().apply {
                                                s =
                                                    IDHCPARTYschemes.ID_HCPARTY; sv = "1.0"; value =
                                                loc.idHcParty
                                            })
                                            cds.add(CDHCPARTY().apply {
                                                s =
                                                    CDHCPARTYschemes.CD_HCPARTY; sv = "1.16"; value =
                                                loc.cdHcParty
                                            })
                                        }
                                    },
                                       code.locationService?.let { svc ->
                                           ContentType().apply {
                                               this.cds.add(CDCONTENT().apply {
                                                   s = CDCONTENTschemes.LOCAL; sv = "1.0"; sl =
                                                   "NIHDI-SERVICE-CD"; value = svc.toString()
                                               })
                                           }
                                       }).filterNotNull())
                                }
                            }, code.requestor?.let { req ->
                                // Dereferenced five times below with `!!`, a missing hcp was a bare 500 before the send
                                val hcp = requireNotNull(req.hcp) { "attest.codes[].requestor.hcp is required when a requestor is given" }
                                ItemType().apply {
                                    ids.add(IDKMEHR().apply {
                                        s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value =
                                        (itemId++).toString()
                                    })
                                    cds.add(CDITEM().apply { s = CD_ITEM; sv = "1.11"; value = "requestor" })
                                    contents.addAll(listOf(ContentType().apply {
                                        hcparty = HcpartyType().apply {
                                            ids.add(IDHCPARTY().apply {
                                                s =
                                                    IDHCPARTYschemes.ID_HCPARTY; sv = "1.0"; value =
                                                hcp.idHcParty
                                            })
                                            hcp.idSsin?.let { ssin ->
                                                ids.add(IDHCPARTY().apply {
                                                    s =
                                                        IDHCPARTYschemes.INSS; sv = "1.0"; value = ssin
                                                })
                                            }
                                            cds.add(CDHCPARTY().apply {
                                                s =
                                                    CDHCPARTYschemes.CD_HCPARTY; sv = "1.16"; value =
                                                hcp.cdHcParty
                                            })
                                            // Optional zones (FR-KHCP-MULT-ALL V01r06 §1.1): absent, never empty.
                                            firstname = hcp.firstName?.takeIf { it.isNotBlank() }
                                            familyname = hcp.lastName?.takeIf { it.isNotBlank() }
                                        }
                                    },
                                       ContentType().apply {
                                           date = dateTime(req.date)
                                               ?: theDayBeforeRefDate
                                       },
                                       code.requestorNorm?.let { norm ->
                                           ContentType().apply {
                                               this.cds.add(CDCONTENT().apply {
                                                   s = CDCONTENTschemes.LOCAL; sv = "1.0"; sl =
                                                   "NIHDI-REQUESTOR-NORM"; value = norm.toString()
                                               })
                                           }
                                       }).filterNotNull())
                                }
                            }, code.takeIf { it.requestor == null && it.requestorNorm == 3 }?.let {
                                ItemType().apply {
                                    ids.add(IDKMEHR().apply {
                                        s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value =
                                        (itemId++).toString()
                                    })
                                    cds.add(CDITEM().apply { s = CD_ITEM; sv = "1.11"; value = "requestor" })
                                    contents.add(
                                        ContentType().apply {
                                            cds.add(CDCONTENT().apply {
                                                s = CDCONTENTschemes.LOCAL
                                                sv = "1.0"
                                                sl = "NIHDI-REQUESTOR-NORM"
                                                value = it.requestorNorm.toString()
                                            })
                                        }
                                    )
                                }
                            }, code.gmdManager?.let { gmdm ->
                                ItemType().apply {
                                    ids.add(IDKMEHR().apply {
                                        s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value =
                                        (itemId++).toString()
                                    })
                                    cds.add(CDITEM().apply { s = CD_ITEM; sv = "1.11"; value = "gmdmanager" })
                                    contents.addAll(listOf(ContentType().apply {
                                        hcparty = HcpartyType().apply {
                                            ids.add(IDHCPARTY().apply {
                                                s =
                                                    IDHCPARTYschemes.ID_HCPARTY; sv = "1.0"; value =
                                                gmdm.idHcParty
                                            })
                                            gmdm.idSsin?.let { ssin ->
                                                ids.add(IDHCPARTY().apply {
                                                    s =
                                                        IDHCPARTYschemes.INSS; sv = "1.0"; value = ssin
                                                })
                                            }
                                            cds.add(CDHCPARTY().apply {
                                                s =
                                                    CDHCPARTYschemes.CD_HCPARTY; sv = "1.16"; value =
                                                gmdm.cdHcParty ?: "persphysician"
                                            })
                                            firstname = gmdm.firstName ?: ""
                                            familyname = gmdm.lastName ?: ""
                                        }
                                    }))
                                }
                            }, code.internship?.let { intern ->
                                ItemType().apply {
                                    ids.add(IDKMEHR().apply {
                                        s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value =
                                        (itemId++).toString()
                                    })
                                    cds.add(CDITEM().apply {
                                        s = CD_ITEM_MYCARENET; sv = "1.6"; value =
                                        "internship"
                                    })
                                    contents.addAll(listOf(ContentType().apply {
                                        hcparty = HcpartyType().apply {
                                            ids.add(IDHCPARTY().apply {
                                                s =
                                                    IDHCPARTYschemes.ID_HCPARTY; sv = "1.0"; value =
                                                intern.idHcParty
                                            })
                                            intern.idSsin?.let { ssin ->
                                                ids.add(IDHCPARTY().apply {
                                                    s =
                                                        IDHCPARTYschemes.INSS; sv = "1.0"; value = ssin
                                                })
                                            }
                                            cds.add(CDHCPARTY().apply {
                                                s =
                                                    CDHCPARTYschemes.CD_HCPARTY; sv = "1.16"; value =
                                                intern.cdHcParty
                                            })
                                            firstname = intern.firstName ?: ""
                                            familyname = intern.lastName ?: ""
                                        }
                                    }))
                                }
                            }, code.cardReading?.let { cr ->
                                ItemType().apply {
                                    ids.add(IDKMEHR().apply {
                                        s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value =
                                        (itemId++).toString()
                                    })
                                    cds.add(CDITEM().apply { s = CD_ITEM_MYCARENET; sv = "1.6"; value = "documentidentity" })
                                    contents.addAll(listOf(ContentType().apply {
                                        date = (dateTime(cr.date) ?: now)
                                        time =
                                            cr.time?.let {
                                                dateTime(cr.date)?.withHourOfDay(it / 10000)
                                                    ?.withMinuteOfHour((it / 100) % 100)
                                                    ?.withSecondOfMinute(it % 100)
                                            }
                                    },
                                                           ContentType().apply {
                                                               cds.add(CDCONTENT().apply {
                                                                   s =
                                                                       CDCONTENTschemes.LOCAL; sv = "1.0"; sl =
                                                                   "NIHDI-ID-DOC-INPUT-TYPE"; value =
                                                                   cr.inputType.toString()
                                                               })
                                                           cr.manualInputReason?.let {
                                                                   cds.add(CDCONTENT().apply {
                                                                       s =
                                                                           CDCONTENTschemes.LOCAL; sv = "1.0"; sl =
                                                   "NIHDI-ID-DOC-MANUAL-INPUT-JUSTIFICATION"; value =
                                                                       it.toString()
                                                                   })
                                                               }
                                                            cr.vignetteReason?.let {
                                                                    cds.add(CDCONTENT().apply {
                                                                        s =
                                                                            CDCONTENTschemes.LOCAL; sv = "1.0"; sl =
                                                                        "NIHDI-ID-DOC-VIGNETTE-USE-JUSTIFICATION"; value =
                                                                        it.toString()
                                                                    })
                                                                }
                                                               cds.add(CDCONTENT().apply {
                                                                   s =
                                                                       CDCONTENTschemes.LOCAL; sv = "1.0"; sl =
                                                                   "NIHDI-ID-DOC-MEDIA-TYPE"; value =
                                                                   cr.mediaType.toString()
                                                               })
                                                           },
                                                           cr.serial?.let {
                                                               ContentType().apply {
                                                                   texts.add(TextType().apply {
                                                                       l =
                                                                           "en"; value = it
                                                                   })
                                                               }
                                                           }).filterNotNull())
                                }
                            }).filterNotNull())
                        }
                    }))
                })
            }
        }
    }

    private fun getEattestCancelSendTransactionRequest(
        now: DateTime,
        hcpNihii: String,
        hcpSsin: String,
        hcpFirstName: String,
        hcpLastName: String,
        hcpQuality: String,
        patientSsin: String,
        patientFirstName: String,
        patientLastName: String,
        patientGender: String,
        traineeSupervisorNihii: String?,
        traineeSupervisorSsin: String?,
        traineeSupervisorFirstName: String?,
        traineeSupervisorLastName: String?,
        guardPostNihii: String?,
        guardPostSsin: String?,
        guardPostName: String?,
        eAttestRef: String,
        reason: String,
        referenceDate: Long?) : SendTransactionRequest {

        val requestAuthorNihii = if(hcpQuality == "guardpost") guardPostNihii else hcpNihii
        val requestAuthorSsin = if(hcpQuality == "guardpost") guardPostSsin else hcpSsin
        // The author of a cancellation is the author of the attestation it cancels, written as the send writes it:
        // hard-coded as a physician, a physiotherapist's cancellation left as persphysician under its own token.
        val requestAuthorCdHcParty = getRequestAuthorCdHcParty(hcpQuality)

        val refDateTime = dateTime(referenceDate) ?: now

        return SendTransactionRequest().apply {
            messageProtocoleSchemaVersion = BigDecimal("1.34")
            request = RequestType().apply {
                id =
                    IDKMEHR().apply {
                        s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value = requestAuthorNihii!!.padEnd(11, '0') + "." +
                        refDateTime.toString("yyyyMMddHHmmss")
                    }
                author = AuthorType().apply {
                    hcparties.add(HcpartyType().apply {
                        ids.add(IDHCPARTY().apply { s = IDHCPARTYschemes.ID_HCPARTY; sv = "1.0"; value = requestAuthorNihii!!.padEnd(11, '0') })
                        ids.add(IDHCPARTY().apply { s = IDHCPARTYschemes.INSS; sv = "1.0"; value = requestAuthorSsin })
                        cds.add(CDHCPARTY().apply {
                            s = CDHCPARTYschemes.CD_HCPARTY; sv = "1.16"; value = requestAuthorCdHcParty
                        })
                        if (hcpQuality == "guardpost") {
                            name = guardPostName
                        } else {
                            firstname = hcpFirstName
                            familyname = hcpLastName
                        }
                    })
                }
                date = refDateTime; time = refDateTime
            }

            kmehrmessage = Kmehrmessage().apply {
                header = HeaderType().apply {
                    standard =
                        StandardType().apply {
                            cd =
                                CDSTANDARD().apply { s = "CD-STANDARD"; sv = "1.35"; value = "20210120" }
                        }
                    ids.add(IDKMEHR().apply { s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value = "1" })
                    date = refDateTime; time = refDateTime
                    sender = SenderType().apply {
                        hcparties.add(HcpartyType().apply {
                            ids.add(IDHCPARTY().apply {
                                s = IDHCPARTYschemes.ID_HCPARTY; sv = "1.0"; value =
                                requestAuthorNihii!!.padEnd(11, '0')
                            })
                            ids.add(IDHCPARTY().apply { s = IDHCPARTYschemes.INSS; sv = "1.0"; value = requestAuthorSsin })
                            cds.add(CDHCPARTY().apply {
                                s = CDHCPARTYschemes.CD_HCPARTY; sv = "1.16"; value = requestAuthorCdHcParty
                            })
                            if (hcpQuality == "guardpost") {
                                name = guardPostName
                            } else {
                                firstname = hcpFirstName
                                familyname = hcpLastName
                            }
                        })
                    }
                    recipients.add(RecipientType().apply {
                        hcparties.add(HcpartyType().apply {
                            cds.add(CDHCPARTY().apply {
                                s = CDHCPARTYschemes.CD_HCPARTY; sv = "1.16"; value =
                                "application"
                            })
                            name = "mycarenet"
                        })
                    })
                }
                folders.add(FolderType().apply {
                    var trnsId = 1

                    ids.add(IDKMEHR().apply { s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value = "1" })
                    patient = PersonType().apply {
                        ids.add(IDPATIENT().apply {
                            s = IDPATIENTschemes.ID_PATIENT; sv = "1.0"; value =
                            patientSsin
                        })
                        firstnames.add(patientFirstName)
                        familyname = patientLastName
                        sex =
                            SexType().apply {
                                cd =
                                    CDSEX().apply {
                                        s = "CD-SEX"; sv = "1.1"; value = try {
                                        CDSEXvalues.fromValue(patientGender)
                                    } catch (e: Exception) {
                                        CDSEXvalues.UNKNOWN
                                    }
                                    }
                            }
                    }
                    transactions.addAll(listOf(TransactionType().apply {
                        var itemId = 1
                        val supervisor = AuthorType().apply {
                            hcparties.add(HcpartyType().apply {
                                ids.add(IDHCPARTY().apply {
                                    s = IDHCPARTYschemes.ID_HCPARTY; sv = "1.0"; value =
                                    traineeSupervisorNihii
                                })
                                ids.add(IDHCPARTY().apply {
                                    s = IDHCPARTYschemes.INSS; sv = "1.0"; value =
                                    traineeSupervisorSsin
                                })
                                cds.add(CDHCPARTY().apply {
                                    s = CDHCPARTYschemes.CD_HCPARTY; sv = "1.16"; value =
                                    if(requestAuthorCdHcParty == "guardpost") "persphysician" else requestAuthorCdHcParty
                                })
                                firstname = traineeSupervisorFirstName
                                familyname = traineeSupervisorLastName
                            })
                        }
                        val author = AuthorType().apply {
                            hcparties.add(HcpartyType().apply {
                                ids.add(IDHCPARTY().apply {
                                    s = IDHCPARTYschemes.ID_HCPARTY; sv = "1.0"; value =
                                    hcpNihii
                                })
                                ids.add(IDHCPARTY().apply {
                                    s = IDHCPARTYschemes.INSS; sv = "1.0"; value =
                                    hcpSsin
                                })
                                cds.add(CDHCPARTY().apply {
                                    s = CDHCPARTYschemes.CD_HCPARTY; sv = "1.16"; value = if(requestAuthorCdHcParty == "guardpost") "persphysician" else requestAuthorCdHcParty
                                })
                                firstname = hcpFirstName
                                familyname = hcpLastName
                            })
                        }

                        ids.add(IDKMEHR().apply {
                            s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value =
                            (trnsId++).toString()
                        })
                        cds.add(CDTRANSACTION().apply { s = CD_TRANSACTION_MYCARENET; sv = "1.5"; value = "cgacancellation" })
                        date = refDateTime; time = refDateTime
                        traineeSupervisorNihii?.let {
                            this.author = supervisor
                        } ?: run {
                            this.author = author
                        }
                        isIscomplete = true
                        isIsvalidated = true
                        item.addAll(listOf(ItemType().apply {
                            ids.add(IDKMEHR().apply {
                                s = IDKMEHRschemes.ID_KMEHR; sv = "1.0"; value =
                                (itemId++).toString()
                            })
                            cds.add(CDITEM().apply {
                                s = CD_ITEM_MYCARENET; sv = "1.6"; value =
                                "invoicingnumber"
                            })
                            contents.addAll(listOf(
                                ContentType().apply {
                                    texts.add(TextType().apply {
                                        l = "en"; value = eAttestRef
                                    })
                                },
                                ContentType().apply {
                                    cds.add(CDCONTENT().apply {
                                        s = CDCONTENTschemes.LOCAL; sl = "NIHDI-CANCELLATION-REASON"; sv = "1.0";  value = reason
                                    })
                                }))
                        }))
                    }))
                })
            }
        }
    }


    /**
     * The amount charged to the patient for one code — the `patientpaid` item of its CGD, and its share of the CGA's.
     *
     * The caller's own figure when it gives one. Otherwise what the connector has always written,
     * `reimbursement + reglementarySupplement` rounded to the cent, so a request without `patientPaid` is unchanged
     * to the byte. kine-data had to carry the patient's amount in `reimbursement` to get it there (its
     * `FhcEAttestGateway::amountsFor`); CGM-BE's fork added the same field for "rechthebbende thuis". Tested on null,
     * not on `> 0`: an explicit 0.00 must be able to leave.
     */
    private fun patientPaidOf(code: Eattest.EattestCode): BigDecimal =
        code.patientPaid?.setScale(2)
            ?: BigDecimal.valueOf(Math.round(((code.reimbursement ?: 0.0) + (code.reglementarySupplement ?: 0.0)) * 100))
                .divide(BigDecimal(100L)).setScale(2, RoundingMode.CEILING)

    private fun dateTime(intDate: Int?) = intDate?.let {
        DateTime(0).withYear(intDate / 10000).withMonthOfYear((intDate / 100) % 100)
            .withDayOfMonth(intDate % 100)
    }

    /** The `date` parameter (`yyyyMMddHHmmss`) as Belgian wall-clock time: see [EattestV3Clock.dateTime]. */
    private fun dateTime(longDate: Long?) = EattestV3Clock.dateTime(longDate)


    /**
     * The errors an acknowledgement carries, rendered against the request that provoked them.
     *
     * `CDERRORMYCARENETschemes` holds exactly two values: an error is coded under `CD-ERROR`, a **refusal** under
     * `CD-REFUSAL-MYCARENET`. Reading only the first dropped every refusal: the `flatMap` yielded an empty set, so
     * the response came back `iscomplete = false` with `errors = []` — a refusal carrying no motive. The last
     * fallback covers a `cd` whose scheme is absent.
     */
    internal fun errorsOf(errors: List<ErrorMyCarenetType>?, requestXml: ByteArray): List<MycarenetError> =
        errors?.flatMap { e ->
            val errorCode = e.cds.find { it.s == CDERRORMYCARENETschemes.CD_ERROR }?.value
                ?: e.cds.find { it.s == CDERRORMYCARENETschemes.CD_REFUSAL_MYCARENET }?.value
                ?: e.cds.firstOrNull()?.value
            errorCode?.let { ec -> extractError(requestXml, ec, e.url, e.description?.value) } ?: setOf()
        } ?: listOf()

    private fun extractError(sendTransactionRequest: ByteArray, ec: String, errorUrl: String?, description: String? = null): Set<MycarenetError> {
        return errorUrl?.let { url ->
            val factory = DocumentBuilderFactory.newInstance()
            factory.isNamespaceAware = true
            val builder = factory.newDocumentBuilder()

            val result = mutableSetOf<MycarenetError>()
            val curratedUrl = if (url.startsWith("/")) url else "/" + url

            // A `not(…)` step or last-step predicate names a missing element; only its parent resolves. `value` has to
            // stay empty: the parent's textContent is the concatenation of everything it holds — SSIN, dates,
            // amounts — which is neither the offending value nor ours to hand back.
            val resolvableUrl = ErrorLocationPath.resolvableSteps(curratedUrl)
            val namesAMissingElement = ErrorLocationPath.namesAMissingElement(curratedUrl)

            try {
                val xpath = xPathFactory.newXPath()
                val expr = xpath.compile(ErrorLocationPath.namespaceAgnostic(resolvableUrl))

            (expr.evaluate(
                builder.parse(ByteArrayInputStream(sendTransactionRequest)),
                XPathConstants.NODESET
                          ) as NodeList).let { it ->
                if (it.length > 0) {
                    var node = it.item(0)
                    val textContent = if (namesAMissingElement) null else node.textContent
                    var base = "/" + nodeDescr(node)
                    while (node.parentNode != null && node.parentNode is Element) {
                        base = "/${nodeDescr(node.parentNode)}$base"
                        node = node.parentNode
                    }
                    val elements =
                        eAttestErrors.values.filter {
                            (it.path == null || it.path == base) && it.code == ec && (it.regex == null || url.matches(Regex(".*" + it.regex + ".*")))
                        }
                    if (elements.isNotEmpty()) {
                        result.addAll(elements.map { ErrorLocationPath.renderedFor(it, textContent) })
                    } else {
                        result.add(
                            MycarenetError(
                                code = ec,
                                path = base,
                                value = textContent,
                                msgFr = description ?: "Erreur $ec",
                                msgNl = description ?: "Fout $ec"
                                          )
                                  )
                    }
                } else {
                    log.warn("eattestv3: error $ec, unresolved location `$url\u00b4")
                    result.add(
                        MycarenetError(
                            code = ec,
                                path = curratedUrl,
                            msgFr = "Erreur générique, xpath invalide",
                            msgNl = "Onbekend foutmelding, xpath ongeldig"
                                      )
                              )
                }
            }
            } catch(e:Exception) {
                log.warn("eattestv3: error $ec, uncompilable location `$url\u00b4", e)
                result.add(
                    MycarenetError(
                        code = ec,
                        path = curratedUrl,
                        msgFr = "Erreur générique, xpath invalide : "+e.message,
                        msgNl = "Onbekend foutmelding, xpath ongeldig : "+e.message
                                  )
                          )
            }
            result
        } ?: setOf()
    }

    private fun nodeDescr(node: Node): String {
        val localName = node.localName ?: node.nodeName?.replace(Regex(".+?:(.+)"), "$1") ?: "unknown"
        val xpath = xPathFactory.newXPath()
        xpath.namespaceContext = object : NamespaceContext {
            override fun getNamespaceURI(prefix: String?) = "http://www.ehealth.fgov.be/standards/kmehr/schema/v1"
            override fun getPrefix(namespaceURI: String?) = "ns1"
            override fun getPrefixes(namespaceURI: String?): Iterator<String> =
                if (namespaceURI == "http://www.ehealth.fgov.be/standards/kmehr/schema/v1") listOf("ns1").iterator() else listOf<String>().iterator()
        }
        return when {
            localName == "transaction" -> "transaction[${xpath.evaluate("ns1:cd[@S=\"CD-TRANSACTION-MYCARENET\"]", node)}]"
            localName == "item" -> "item[${xpath.evaluate("ns1:cd[@S=\"CD-ITEM-MYCARENET\" or @S=\"CD-ITEM\"]", node)}]"
            localName == "cd" && node is Element -> {
                if (node.getAttribute("SL")?.isNotEmpty() == true) "cd[${node.getAttribute("SL")}]" else "cd[${node.getAttribute("S")}]"
            }
            // BE-KERR-EAT3 v03r04 locates CE 267-271, 274 and 279 on `content/id[@SL="OAreferencesystemname"]`,
            // the decision reference. Only an id carrying an SL is qualified: the ID-HCPARTY / ID-PATIENT /
            // ID-KMEHR ids carry none, so every path the catalogue already held is rebuilt as before.
            localName == "id" && node is Element && node.getAttribute("SL").isNotEmpty() -> "id[${node.getAttribute("SL")}]"
            else -> localName
        }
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
        val encryptedKnowContent = builder.sign(credential, content.toByteArray(charset("UTF-8")), options)
        return crypto.seal(
            Crypto.SigningPolicySelector.WITH_NON_REPUDIATION,
            KeyDepotManagerImpl.getInstance(keyDepotService).getEtkSet(
                IdentifierType.CBE,
                820563481L,
                "MYCARENET",
                null,
                false
                                                                      ),
            encryptedKnowContent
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

    /**
     * The quality the KMEHR and CommonInput are written with. Absent, it is the one the token was requested
     * with (or guardpost when a guard post is named). Present, it must be a quality this domain knows how to
     * write and must agree with the token: MyCareNet refuses a mismatch with an opaque SAML_VALIDATION_ERROR,
     * and an unknown value used to be written as persphysician. A guard post signs under a physician's token,
     * so guardpost is the one value allowed to differ.
     */
    private fun resolveHcpQuality(explicit: String?, guardPostNihii: String?, tokenQuality: String): String {
        val guardPost = guardPostNihii?.trim()?.takeIf { it.isNotEmpty() }
        val quality = explicit?.trim()?.takeIf { it.isNotEmpty() }
        val resolved = quality ?: guardPost?.let { "guardpost" } ?: tokenQuality
        require(resolved in HCPARTY_CODES) {
            if (quality != null) "Unknown hcpQuality '$quality': eAttest v3 knows ${HCPARTY_CODES.keys.joinToString()}"
            else "The token was requested as '$tokenQuality', which eAttest v3 cannot write: it knows ${HCPARTY_CODES.keys.joinToString()}"
        }
        require(quality == null || quality == "guardpost" || quality == tokenQuality) {
            "hcpQuality '$quality' contradicts the token, requested as '$tokenQuality'"
        }
        // guardpost authors the KMEHR under the guard post's NIHII; without one it used to die on a bare !! (500)
        require(resolved != "guardpost" || guardPost != null) { "hcpQuality 'guardpost' needs a guardPostNihii" }
        return resolved
    }

    private fun getRequestAuthorCdHcParty(hcpQuality: String): String =
        HCPARTY_CODES[hcpQuality] ?: throw IllegalArgumentException("No CD-HCPARTY for hcpQuality '$hcpQuality'")
}
