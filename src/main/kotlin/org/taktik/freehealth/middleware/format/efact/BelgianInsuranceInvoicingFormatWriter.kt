/*
 * Copyright (C) 2018 iCure SA
 *
 * This file is part of iCureBackend.
 *
 * iCureBackend is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License version 2 as published by
 * the Free Software Foundation.
 *
 * iCureBackend is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with iCureBackend.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.taktik.freehealth.middleware.format.efact

import org.taktik.freehealth.middleware.domain.common.InsuranceParameter
import org.taktik.freehealth.middleware.domain.common.Patient
import org.taktik.freehealth.middleware.dto.common.Gender
import org.taktik.freehealth.middleware.dto.efact.*
import org.taktik.freehealth.middleware.format.StringUtils
import org.taktik.freehealth.middleware.format.WriterSession
import org.taktik.freehealth.middleware.format.efact.segments.Record10Description
import org.taktik.freehealth.middleware.format.efact.segments.Record20Description
import org.taktik.freehealth.middleware.format.efact.segments.Record25Description
import org.taktik.freehealth.middleware.format.efact.segments.Record50Description
import org.taktik.freehealth.middleware.format.efact.segments.Record51Description
import org.taktik.freehealth.middleware.format.efact.segments.Record52Description
import org.taktik.freehealth.middleware.format.efact.segments.Record80Description
import org.taktik.freehealth.middleware.format.efact.segments.Record90Description
import org.taktik.freehealth.middleware.format.efact.segments.Segment200Description
import org.taktik.freehealth.middleware.format.efact.segments.Segment300Description
import org.taktik.freehealth.middleware.format.efact.segments.Segment400Record95Description
import org.taktik.freehealth.middleware.format.efact.segments.Segment500Record96Description
import org.taktik.freehealth.utils.FuzzyValues
import java.io.IOException
import java.io.Writer
import java.math.BigInteger
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.time.Clock
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Arrays
import java.util.Calendar
import java.util.GregorianCalendar

/**
 * [clock] gives the creation date written in every record (`yyyyMMdd`; no record carries a time). The system clock by
 * default, as before. A fixed clock makes the file reproducible: `POST /efact/flatcore/replay` rebuilds, on another
 * day, the exact file a batch was deposited with (Kiné-Desk, RET-OLI23-D, 19/11/2026).
 */
class BelgianInsuranceInvoicingFormatWriter(private val writer: Writer, private val clock: Clock = Clock.systemDefaultZone()) {
    private val dtf = DateTimeFormatter.ofPattern("yyyyMMdd")

    companion object {
        /** Physiotherapist, as written to ET 10 Z 18 from [InvoiceSender.professionCode]. */
        const val KINE_PROFESSION_CODE = 50

        /** ET 20 Z 43a, the card number: 10 N, not ours to fill when the engagement comes from the MDA. */
        private const val CARD_NUMBER_UNKNOWN = "0000000000"

        /** ET 20 Z 43b, the card version: 2 N, same. */
        private const val CARD_VERSION_UNKNOWN = "00"

        /** ET 20 Z 44: 1 N, `2` = the data comes from a consultation of the network (instructions, p. 275). */
        private const val ORIGIN_NETWORK_CONSULTATION = "2"

        /** The file's encoding, "ASCII limites aux caracteres reels ($20 a $7E)" (instructions, p. 13). */
        private val PRINTABLE_ASCII = 0x20..0x7E
    }

    private fun getInsurabilityParameters(patient: Patient, parameter: InsuranceParameter): String? {
        patient.insurabilities
        if (patient.insurabilities.isNotEmpty()) {
            val parameters = patient.insurabilities[0].parameters
            return parameters[parameter.name]
        }
        return null
    }

    /**
     * A date zone of the invoice, as yyyyMMdd. Read with `!!` twice — the field, then the parse — a missing or
     * impossible date was a 500 NullPointerException naming nothing; it is a 400 naming the field and the zone.
     * The value itself is not echoed.
     */
    private fun requiredDate(value: Long?, field: String, zone: String): String {
        val date = try {
            FuzzyValues.getLocalDateTime(requireNotNull(value) { "$field is required ($zone)" })
        } catch (e: java.time.DateTimeException) {
            null
        }
        return requireNotNull(date) { "$field is not a valid date ($zone)" }.format(dtf)
    }

    private fun getInsurabilityIdentificationNumber(patient:Patient): String?{
        if(patient.insurabilities.isNotEmpty()){
            return patient.insurabilities[0].identificationNumber
        }
        return null
    }

    fun getDestCode(affCode: String, invoiceSender: InvoiceSender, returnAffCodeIfMH: Boolean = false): String {
        val firstCode = affCode.substring(0, 3).replace("[^0-9]".toRegex(), "")

        return if (invoiceSender.isMedicalHouse) {
            if (returnAffCodeIfMH) firstCode else {
                if (affCode.startsWith("3")) {
                    if (Arrays.asList("304", "305", "309", "311", "315", "317", "319", "322", "323", "325").contains(firstCode)) "300"
                    else "306"
                } else firstCode
            }
        } else {
            if (affCode.startsWith("3")) {
                if (Arrays.asList("304", "305", "309", "311", "315", "317", "319", "322", "323", "325").contains(firstCode)){
                    "300"
                }else{
                    firstCode
                }
            } else firstCode
        }
    }

    //022464328
    @Throws(IOException::class)
    fun write200and300(sender: InvoiceSender,
                       numericalRef: Long,
                       fileRef: String,
                       fileVersion: Int,
                       sendingNumber: Long,
                       invoicingYear: Int,
                       invoicingMonth: Int,
                       isTest: Boolean) {
        val ws200 = WriterSession(writer, Segment200Description)

        val creationDate = LocalDateTime.now(clock)
        val formattedCreationDate = creationDate.format(dtf)

        assert(formattedCreationDate.length == 8)

        ws200.write("200", 920000)
        ws200.write("2001", 0)
        ws200.write("201", 2)//version2
        ws200.write("2011", 0)
        ws200.write("202", fileVersion)
        ws200.write("2021", 0)
        ws200.write("203", 0)
        ws200.write("2031", 0)
        ws200.write("204", numericalRef)
        ws200.write("2041", 0)
        ws200.write("205", 0)
        ws200.write("2051", 0)
        ws200.write("206", 0)

        ws200.writeFieldsWithoutCheckSum()

        // The three sender fields of the 300 header are mandatory. `!!` turned a missing one into a bare 500
        // NullPointerException naming nothing (07/10/2026, /efact/flat with a sender lacking lastName);
        // `requireNotNull` throws IllegalArgumentException, which ExceptionHandlers maps to a 400 that names it.
        val ws300 = WriterSession(writer, Segment300Description)

        ws300.write("300", invoicingYear * 100 + invoicingMonth)
        ws300.write("3001", 0)
        ws300.write("301", sendingNumber)
        ws300.write("3011", 0)
        ws300.write("302", formattedCreationDate)
        ws300.write("3021", 0)
        ws300.write("303", fileRef)
        ws300.write("3031", 0)
        ws300.write("304", if (isTest) 9991999 else 1999)
        ws300.write("3041", 0)
        ws300.write("305", StringUtils.removeDiacriticalMarks(requireNotNull(sender.lastName) { "sender.lastName is required (ET 300 Z 305)" }))
        ws300.write("3051", 0)
        ws300.write("306", StringUtils.removeDiacriticalMarks(requireNotNull(sender.firstName) { "sender.firstName is required (ET 300 Z 306)" }))
        ws300.write("3061", 0)
        ws300.write("307", requireNotNull(sender.phoneNumber) { "sender.phoneNumber is required (ET 300 Z 307)" })
        ws300.write("3071", 0)
        ws300.write("308", 3)
        ws300.write("3081", 0)
        ws300.write("309", 1)
        ws300.write("3091", 0)
        ws300.write("310", 0)

        ws300.writeFieldsWithoutCheckSum()
    }

    @Throws(IOException::class)
    fun write400(oa: String, numericalRef: Long?, recordsCount: Long, codesNomenclature: List<Long>, amount: Long) {
        val ws = WriterSession(writer, Segment400Record95Description)

        val numRef = if (numericalRef!!.toString().length > 12) numericalRef.toString().takeLast(12) else numericalRef.toString()

        val creationDate = LocalDateTime.now(clock)
        val formattedCreationDate = creationDate.format(dtf)
        assert(formattedCreationDate.length == 8)

        var cs = BigInteger.ZERO
        for (codeValue in codesNomenclature) {
            cs = cs.add(BigInteger.valueOf(codeValue))
        }
        var modulo = cs.mod(BigInteger.valueOf(97)).toLong()
        modulo = if (modulo == 0L) 97 else modulo

        ws.write("400", 95)
        ws.write("4001", 0)
        ws.write("401", oa)
        ws.write("4011", 0)
        ws.write("402", numRef)
        ws.write("4021", 0)
        ws.write("403", if (amount >= 0) "+" else "-")
        ws.write("404", Math.abs(amount))
        ws.write("4041", 0)
        // Account B carries the sign of the record, even at a zero amount. Blank was tried on the reading of 920000
        // v02 r03 (ZONE 405, control 15) and the first real answer refuted it: OA 100 returned 920999 with
        // Z 4061 = 40 "Erreur code signe (# de + ou -)" on a kine file whose Z 405 was blank (acceptance,
        // 07/10/2026, send 001). Same sign as Z 403: annex 7 section 2.c, one sign per record.
        ws.write("405", if (amount >= 0) "+" else "-")
        ws.write("406", 0)
        ws.write("4061", 0)
        ws.write("407", if (amount >= 0) "+" else "-")
        ws.write("408", Math.abs(amount))
        ws.write("4081", 0)
        ws.write("409", recordsCount)
        ws.write("4091", 0)
        ws.write("410", modulo)
        ws.write("4101", 0)
        // Account C carries the sign of the record, like accounts A and B (annex 7 section 2.c: one sign per
        // record). A hard "+" put "+" next to a "-" on a pure credit note.
        ws.write("411", if (amount >= 0) "+" else "-")
        ws.write("412", 0)
        ws.write("413", "")

        ws.writeFieldsWithoutCheckSum()
    }

    @Throws(IOException::class)
    fun write960000(oa: String, recordsCount: Long, codesNomenclature: List<Long>, amount: Long) {
        val ws = WriterSession(writer, Segment500Record96Description)

        val creationDate = LocalDateTime.now(clock)
        val formattedCreationDate = creationDate.format(dtf)
        assert(formattedCreationDate.length == 8)

        var cs = BigInteger.ZERO
        for (`val` in codesNomenclature) {
            cs = cs.add(BigInteger.valueOf(`val`))
        }
        var modulo = cs.mod(BigInteger.valueOf(97)).toLong()
        modulo = if (modulo == 0L) 97 else modulo

        ws.write("500", 96)
        ws.write("5001", 0)
        ws.write("501", oa.substring(0, 1) + "99")
        ws.write("5011", 0)
        ws.write("502", 0)
        ws.write("5021", 0)
        ws.write("503", if (amount >= 0) "+" else "-")
        ws.write("504", Math.abs(amount))
        ws.write("5041", 0)
        // Same as Z 405: the sign of the record. The same 920999 returned Z 5061 = 20 on a blank Z 505.
        ws.write("505", if (amount >= 0) "+" else "-")
        ws.write("506", 0)
        ws.write("5061", 0)
        ws.write("507", if (amount >= 0) "+" else "-")
        ws.write("508", Math.abs(amount))
        ws.write("5081", 0)
        ws.write("509", recordsCount)
        ws.write("5091", 0)
        ws.write("510", modulo)
        ws.write("5101", 0)
        // Account C carries the sign of the record, like accounts A and B (annex 7 section 2.c: one sign per
        // record). A hard "+" put "+" next to a "-" on a pure credit note.
        ws.write("511", if (amount >= 0) "+" else "-")
        ws.write("512", 0)
        ws.write("513", "")

        ws.writeFieldsWithoutCheckSum()
    }

    @Throws(IOException::class)
    fun writeFileHeader(recordNumber: Int,
                        sender: InvoiceSender,
                        fileVersion: Long,
                        sendingNumber: Long,
                        invoicingYear: Int,
                        invoicingMonth: Int,
                        batchRef: String,
                        invoiceContent: Int? = 40): Int {

        val ws = WriterSession(writer, Record10Description)

        val creationDate = LocalDateTime.now(clock)
        val formattedCreationDate = creationDate.format(dtf)
        assert(formattedCreationDate.length == 8)

        ws.write("2", recordNumber)
        ws.write("4", fileVersion)
        ws.write("7", sendingNumber)
        ws.write("13", invoiceContent)
        ws.write("14", sender.nihii.toString().padEnd(11, '0'))
        if(!sender.isMedicalHouse && sender.professionCode != null) ws.write("18", sender.professionCode)
        ws.write("22", invoicingYear)
        ws.write("23", invoicingMonth)
        ws.write("25", formattedCreationDate)
        ws.write("27", sender.bce)
        ws.write("28", batchRef)
        ws.write("31", sender.bic)
        ws.write("36", sender.iban)

        ws.writeFieldsWithCheckSum()

        return recordNumber+1
    }

    @Throws(IOException::class)
    fun writeRecordHeader(recordNumber: Int,
                          sender: InvoiceSender,
                          invoiceNumber: Long?,
                          treatmentReason: InvoicingTreatmentReasonCode,
                          invoiceRef: String,
                          patient: Patient,
                          insuranceCode: String,
                          ignorePrescriptionDate: Boolean,
                          hospitalisedPatient: Boolean,
                          creditNote: Boolean,
                          relatedBatchSendNumber: Long?,
                          relatedBatchYearMonth: Long?,
                          relatedInvoiceIoCode: String?,
                          relatedInvoiceNumber: Long?,
                          magneticInvoice: Boolean? = false,
                          startOfCoveragePeriod: Long?,
                          admissionDate: Long?,
                          locationNihii: String?,
                          locationService: Int?,
                          paymentApproval: String? = null
        ): Int {

        val ws = WriterSession(writer, Record20Description)

        val creationDate = LocalDateTime.now(clock)
        val formattedCreationDate = creationDate.format(dtf)

        assert(formattedCreationDate.length == 8)

        var identificationNumber: String? = getInsurabilityIdentificationNumber(patient);

        val tc1String = getInsurabilityParameters(patient, InsuranceParameter.tc1)
        val ct1 = if (tc1String != null && tc1String != "") Integer.valueOf(tc1String) else 0
        val tc2String = getInsurabilityParameters(patient, InsuranceParameter.tc2)
        val ct2 = if (tc2String != null && tc2String != "") Integer.valueOf(tc2String) else 0
        var noSIS: String? = if (!patient.ssin.isNullOrBlank()) patient.ssin!!.replace("[^0-9]".toRegex(), "") else if (patient.ssin.isNullOrBlank() && !identificationNumber.isNullOrBlank()) identificationNumber else ""


        ws.write("2", recordNumber)
        //Silly rules for this field
        var affCode = insuranceCode

        if (affCode.startsWith("2") || affCode.startsWith("4") || affCode.startsWith("5")) {
            affCode = "000"
        }

        //Patient is hospitalized
        if(!locationNihii.isNullOrBlank()){
            ws.write("5", admissionDate)
            ws.write("13", locationService)
            ws.write("15", locationNihii)
        }

        ws.write("7", affCode)
        ws.write("8a", noSIS)
        ws.write("9", if (patient.gender == null || patient.gender == Gender.male) 1 else 2)
        ws.write("10", if (hospitalisedPatient) 1 else 3)
        ws.write("11", if (relatedInvoiceNumber == null) 0 else { if(!creditNote) 1 else 3 })
        ws.write("14", sender.nihii.toString().padEnd(11, '0'))
        ws.write("16", if (ignorePrescriptionDate) 1 else 0)
        ws.write("17", treatmentReason.code)

        //Silly rules for this field
        val destCode = getDestCode(insuranceCode, sender)
        val relatedDestCode = if (relatedInvoiceIoCode != null) getDestCode(relatedInvoiceIoCode, sender) else null

        ws.write("18", destCode)
        ws.write("20", startOfCoveragePeriod)
        ws.write("24", invoiceNumber)
        ws.write("27", ct1 * 1000 + ct2)
        ws.write("29", relatedInvoiceNumber)
        ws.write("28", invoiceRef)
        ws.write("32", (if (!patient.ssin.isNullOrBlank()) 1 else 0) )
        ws.write("34", relatedBatchSendNumber)
        ws.write("37", relatedDestCode)
        ws.write("41", relatedBatchYearMonth)
        ws.write("47", (if (magneticInvoice!!) formattedCreationDate else "00000000"))
        writeNetworkReference(ws, paymentApproval)

        ws.writeFieldsWithCheckSum()

        return recordNumber+1
    }

    /**
     * ET 20 Z 42-43-44-45, the network reference data: the payment approval the MDA returned, in the 48 positions
     * the instructions de facturation electronique lay out at p. 275 as `32 A + 10 N + 2 N + 1 N + 3 N`.
     *
     * The client supplies only the 32 alphanumerical positions - the structure is a fact of the format, not of the
     * caller - and the sixteen that follow are composed here: card number (10 N) and card version (2 N) are not
     * ours to fill, the origin (1 N) is `2`, "consultation du reseau", and the last three are reserve.
     *
     * When nothing is supplied the zone is left alone: its own default value is forty-eight zeroes, which is what
     * p. 275 prescribes when the network was not consulted. Nothing is inferred from an absent value - in
     * particular the origin digit is not written as `0`, because that would claim an answer nobody gave.
     *
     * "Alphanumerical" is the format's word, not "letters and digits" (#117): p. 71 says "Dans les zones
     * alphanumeriques tous les caracteres sont en principe autorises", and p. 13 bounds the whole file: "L'encodage
     * est ASCII limites aux caracteres reels ($20 a $7E)". A real engagement returned by HR Rail carries a `+`, and
     * a letters-and-digits check refused the whole batch with a 400. The bound that remains is the file's own: one
     * byte per character, so that the 350 positions of the record stay where they are. The check digits already count
     * every other sign as 37 (p. 239, `WriterSession.checksum`).
     */
    private fun writeNetworkReference(ws: WriterSession, paymentApproval: String?) {
        val approval = paymentApproval?.trim()?.takeIf { it.isNotEmpty() } ?: return
        // A wrong length must be refused, not completed: the sector catalogue answers 204225 F, "Numero d'agrement
        // de la consultation du reseau incorrect". The value itself never reaches the message.
        require(approval.length == Record20Description.PAYMENT_APPROVAL_LENGTH) {
            "paymentApproval (ET 20 Z 42-45) expected exactly ${Record20Description.PAYMENT_APPROVAL_LENGTH} " +
                "printable ASCII characters, got ${approval.length} characters"
        }
        require(approval.all { it.code in PRINTABLE_ASCII }) {
            "paymentApproval (ET 20 Z 42-45) expected exactly ${Record20Description.PAYMENT_APPROVAL_LENGTH} " +
                "printable ASCII characters, got a character outside \$20-\$7E"
        }
        ws.write("42", approval + CARD_NUMBER_UNKNOWN + CARD_VERSION_UNKNOWN + ORIGIN_NETWORK_CONSULTATION + "000")
    }

    @Throws(IOException::class)
    fun writeMediprimaRecord(
        recordNumber: Int,
        sender: InvoiceSender,
        invoice: Invoice
    ): Int{
        val ws = WriterSession(writer, Record25Description)
        var patient = invoice.patient!!
        var invoiceNumber = invoice.invoiceNumber!!
        var invoiceRef = invoice.invoiceRef!!
        var urgencyMedicalAssistance = invoice.options?.get("urgencyMedicalAssistance") == "true"
        var codeCover = invoice.options?.get("codeCover") ?: "0000000000"
        var cbePcsa = invoice.options?.get("cbePcsa") ?: ""
        var cardNumber = invoice.options?.get("cardNumber") ?: "000000000000"
        var cardVersion = invoice.options?.get("cardVersion") ?: "000000"
        var establishmentStayNumber = invoice.options?.get("establishmentStayNumber") ?: ""
        var refElectronicAMU = invoice.options?.get("refElectronicAMU") ?: ""

        ws.write("2", recordNumber)
        ws.write("7", "690")
        ws.write("8", if (patient.ssin != null) patient.ssin!!.replace("[^0-9]".toRegex(), "") else "")
        ws.write("9", if (patient.gender == null || patient.gender == Gender.male) 1 else 2)
        ws.write("12", if (urgencyMedicalAssistance) 1 else 0)
        ws.write("14", sender.nihii.toString().padEnd(11, '0'))
        ws.write("15", establishmentStayNumber)
        ws.write("18", "690")
        ws.write("24,25", invoiceNumber)
        ws.write("27", codeCover)
        ws.write("28", invoiceRef)
        ws.write("32", 1)
        ws.write("38", cbePcsa)
        ws.write("47,48,49", refElectronicAMU)
        ws.write("56,57,58", cardNumber)
        ws.write("59", cardVersion)

        ws.writeFieldsWithCheckSum()
        return recordNumber+1
    }

    @Throws(IOException::class)
    /**
     * ET 50 Z 15, and therefore ET 52 Z 15 with it.
     *
     * ET 50 ZONE 15 (p. 468) is "le numero d'identification du dispensateur de soins qui a reellement effectue la
     * prestation", so it reads the item, not the sender of the batch. Annexe 26.4 (p. 204) then prescribes for the
     * type 52 record "15  Identification dispensateur  = ET 50 Z 15" — an equality, which is why both records read
     * this one function rather than each deciding for itself. A medical house keeps ET 50's own exception: it bills
     * 109594 and 400396 under its own number, and leaves the zone empty for everything else.
     *
     * Nothing is padded here. The zone is 12 N, so [Zone] completes it on the left with zeroes, which is what
     * p. 468 asks for ("toujours precede d'un zero dans la premiere position"). Completing on the right would turn
     * a ten position identification into a different, larger number without malforming anything.
     */
    private fun providerIdentification(sender: InvoiceSender, icd: InvoiceItem): Any? = when {
        !sender.isMedicalHouse -> icd.doctorIdentificationNumber
        icd.codeNomenclature == 109594L || icd.codeNomenclature == 400396L -> sender.nihii
        else -> null
    }

    fun writeRecordContent(recordNumber: Int,
                           sender: InvoiceSender,
                           invoicingYear: Int?,
                           invoicingMonth: Int?,
                           patient: Patient,
                           creditNote: Boolean,
                           insuranceCode: String,
                           icd: InvoiceItem,
                           magneticInvoice: Boolean? = false): Int {
        val ws = WriterSession(writer, Record50Description)

        val creationDate = LocalDateTime.now(clock)
        val formattedCreationDate = creationDate.format(dtf)

        val isDentist = sender.nihii.toString().take(2).toInt() in 30..39

        assert(formattedCreationDate.length == 8)

        val nf11 = DecimalFormat("00000000000")
        val nf9 = DecimalFormat("000000000")
        val nf4 = DecimalFormat("0000")

        val c = GregorianCalendar()
        c.set(Calendar.YEAR, invoicingYear!!)
        c.set(Calendar.MONTH, invoicingMonth!! - 1)
        c.set(Calendar.DAY_OF_MONTH, 1)
        c.add(Calendar.MONTH, 1)
        c.add(Calendar.DAY_OF_MONTH, -1)

        var noSIS: String? = if (patient.ssin != null) patient.ssin else ""
        noSIS = noSIS!!.replace("[^0-9]".toRegex(), "")

        ws.write("2", recordNumber)
        ws.write("3", (icd.percentNorm ?: InvoicingPercentNorm.None).code)
        ws.write("4", icd.codeNomenclature)
        ws.write("5", requiredDate(icd.dateCode, "items[].dateCode", "ET 50 Z 5"))
        ws.write("6a", if(icd.endDateCode != null) requiredDate(icd.endDateCode, "items[].endDateCode", "ET 50 Z 6a") else requiredDate(icd.dateCode, "items[].dateCode", "ET 50 Z 6a"))

        var affCode = insuranceCode

        if (affCode.startsWith("2") || affCode.startsWith("5") || (magneticInvoice!! && affCode.startsWith("4"))) {
            affCode = "000"
        }

        ws.write("7", affCode)
        ws.write("8a", noSIS)
        ws.write("9", if (patient.gender == null || patient.gender == Gender.male) 1 else 2)
        ws.write("12", (icd.timeOfDay?: InvoicingTimeOfDay.Other).code)
        ws.write("13",990)
        if (sender.isMedicalHouse) ws.write("14", sender.nihii) else if (icd.options?.get("careLocationNihii")?.isNotEmpty() == true) ws.write("14", icd.options?.get("careLocationNihii")) else null
        ws.write("15", providerIdentification(sender, icd))
        //ws.write("16", if (sender.isMedicalHouse) 0 else if (icd.gnotionNihii == null || icd.gnotionNihii?.let { it.isEmpty() } == true) 1 else 4)
        ws.write("16",
            when {
                isDentist -> 1
                sender.isMedicalHouse && icd.codeNomenclature != 109594L && icd.codeNomenclature != 400396L -> 0
                icd.gnotionNihii?.isNotEmpty() == true -> 4
                icd.internshipNihii?.isNotEmpty() == true -> 5
                else -> 1
            })
        ws.write("17", icd.relatedCode)
        ws.write("19",( if (icd.reimbursedAmount > 0) "+"
            else if (icd.reimbursedAmount < 0) "-"
            else if (creditNote) "-"   // zero case when credit note applies
            else "+"                   // zero case otherwise
            ) + nf11.format(Math.abs(icd.reimbursedAmount)))
        if(icd.prescriberNorm?.code != 0 && icd.prescriberNorm?.code !=3 && icd.prescriberNorm?.code !=4) ws.write("20", icd.prescriptionDate)// todo enlever le code 4 quand on fera infi cfr bible factu pg 473
        ws.write("22",( if (icd.units > 0) "+"
            else if (icd.units < 0) "-"
            else if (creditNote) "-"   // zero case when credit note applies
            else "+"                   // zero case otherwise
            ) + nf4.format(Math.abs(icd.units)))
        ws.write("23", (icd.derogationMaxNumber ?: InvoicingDerogationMaxNumberCode.Other).code)
        ws.write("24", icd.prescriberNihii)
        ws.write("26", (icd.prescriberNorm ?: InvoicingPrescriberCode.None).code)
        ws.write("27",(if (icd.patientFee > 0) "+"
            else if (icd.patientFee < 0) "-"
            else if (creditNote) "-"   // zero case when credit note applies
            else "+"                   // zero case otherwise
            ) + nf9.format(Math.abs(icd.patientFee)))
        ws.write("28", icd.invoiceRef)
        ws.write("29", icd.anatomy ?: "00")
        ws.write("30",(if (icd.doctorSupplement > 0) "+"
            else if (icd.doctorSupplement < 0) "-"
            else if (creditNote) "-"   // zero case when credit note applies
            else "+"                   // zero case otherwise
            ) + nf9.format(Math.abs(icd.doctorSupplement)))
        ws.write("32", icd.override3rdPayerCode?. let { if (it == "N") it else "0" } ?: "0")
        ws.write("33", icd.personalInterventionCoveredByThirdPartyCode?. let { if (it >= 0) it else 0 } ?: 0)//MAF Zone 33 todo //Mettre 1 si a charge du medecin
        ws.write("34", (icd.sideCode?: InvoicingSideCode.None).code)
        ws.write("35", sender.conventionCode)
        ws.write("44", icd.productLabel)
        //47 conditional: before 01/07/2019 0000000, after 01/07/2019 +0000000
        ws.write("47",
            when {
                invoicingMonth >= 7 && invoicingYear >= 2019 -> "+0000000"
                invoicingYear >= 2020 -> "+0000000"
                else -> "00000000"
            })
        //ws.write("49",icd.gnotionNihii)
        ws.write("49", when {
            icd.gnotionNihii?.isNotEmpty() == true -> icd.gnotionNihii
            icd.internshipNihii?.isNotEmpty() == true -> icd.internshipNihii
            else -> null
        })

        ws.writeFieldsWithCheckSum()
        return recordNumber+1
    }

    @Throws(IOException::class)
    fun writeInvolvementRecordContent(recordNumber: Int,
                                      sender: InvoiceSender,
                                      invoicingYear: Int?,
                                      invoicingMonth: Int?,
                                      patient: Patient,
                                      creditNote: Boolean,
                                      icd: InvoiceItem,
                                      isMediprima: Boolean? = false): Int {
        val ws = WriterSession(writer, Record51Description)

        val creationDate = LocalDateTime.now(clock)
        val formattedCreationDate = creationDate.format(dtf)

        val isDentist = sender.nihii.toString().take(2).toInt() in 30..39

        assert(formattedCreationDate.length == 8)

        val nf3 = DecimalFormat("000")
        val nf11 = DecimalFormat("00000000000")

        val c = GregorianCalendar()
        c.set(Calendar.YEAR, invoicingYear!!)
        c.set(Calendar.MONTH, invoicingMonth!! - 1)
        c.set(Calendar.DAY_OF_MONTH, 1)
        c.add(Calendar.MONTH, 1)
        c.add(Calendar.DAY_OF_MONTH, -1)

        var noSIS: String? = if (patient.ssin != null) patient.ssin else ""
        noSIS = noSIS!!.replace("[^0-9]".toRegex(), "")

        val tc1String = getInsurabilityParameters(patient, InsuranceParameter.tc1)
        val ct1 = if (tc1String != null && tc1String != "") Integer.valueOf(tc1String) else 0
        val tc2String = getInsurabilityParameters(patient, InsuranceParameter.tc2)
        val ct2 = if (tc2String != null && tc2String != "") Integer.valueOf(tc2String) else 0

        ws.write("2", recordNumber)
        ws.write("3", 0)
        ws.write("4", icd.codeNomenclature)
        ws.write("5", requiredDate(icd.dateCode, "items[].dateCode", "ET 51 Z 5"))
        ws.write("8a", noSIS)
        ws.write("15", icd.doctorIdentificationNumber)
        if (isDentist && icd.relatedCode !== null) {
            val relatedCode = icd.relatedCode.toString();
            ws.write("17", relatedCode.take(3))
            ws.write("18", relatedCode.takeLast(3))
        }
        else {
            ws.write("17", 0)
        }
        ws.write("19", (
            if (icd.reimbursedAmount > 0) "+"
            else if (icd.reimbursedAmount < 0) "-"
            else if (creditNote) "-"   // zero case when credit note applies
            else "+"                   // zero case otherwise
            ) + nf11.format(Math.abs(icd.reimbursedAmount)))
        ws.write("27", (if (isMediprima!!) icd.options?.get("coveringCode") else "0000" + nf3.format(ct1) + nf3.format(ct2)))
        ws.write("42", icd.insuranceRef)
        ws.write("55", requiredDate(icd.insuranceRefDate, "items[].insuranceRefDate", "ET 51 Z 55"))

        ws.writeFieldsWithCheckSum()
        return recordNumber+1
    }

    /**
     * Writes an ET 52. It carries the electronic identity document data *and* ET 52 Z 19, the agreement number that
     * INAMI annexe 26.4 makes mandatory for physiotherapists. The record is produced as soon as
     * [InvoiceItem.eidItem] or [InvoiceItem.agreementNumber] is set, and when both are set they end up in the same
     * record, as annexe 26.4 prescribes.
     *
     * An agreement number *alone* is enough, for a physiotherapist as for anybody else: the identity zones stay at
     * their default when there was no card reading. Source, "Instructions de facturation electronique" (INAMI, read
     * 26/08/2026): the zone descriptions ET 52 ZONE 9 (p. 543, 1 A - 49) and ZONE 10 (p. 544, 1 A - 50) both open
     * with "Zone facultative jusqu'a ce que la verification de l'identite du patient par lecture du document
     * d'identite devienne obligatoire. Pour les praticiens de l'art infirmier, l'obligation entrera en vigueur le
     * 1/10/2017." - nursing is the only profession given a date. ZONE 19 (p. 551, 20 A - 132) carries the opposite:
     * "(4) A partir du 01/05/22, cette zone doit obligatoirement etre completee par les kinesitherapeutes."
     *
     * Eight of the seventeen ET 52 zone descriptions carry that "facultative jusqu'a" clause - Z 3, 6a-6b, 9, 10,
     * 11, 12-13, 16, 17, i.e. every identity capture zone - and Z 19 is the only non structural zone without it.
     * That is exactly what the title of annexe 26.4 (p. 204) says: "Enregistrement de type 52 (facultatif, sauf
     * zone 19)". This code used to read that annexe's "Obligation de completer" column alone and refuse the
     * combination; the column is qualified by the zone descriptions, and p. 543 was republished 28/04/2026, later
     * than annexe 26.4 (published 28/06/2022).
     *
     * No identity document data is ever fabricated here: with a null [InvoiceItem.eidItem] the eID zones keep their
     * default, and nothing is invented.
     */
    @Throws(IOException::class)
    fun writeEid(recordNumber: Int,
                 icd: InvoiceItem, patient: Patient, invoiceSender: InvoiceSender): Int {
        val ws = WriterSession(writer, Record52Description)

        if (icd.eidItem == null && icd.agreementNumber == null) { return recordNumber }

        val agreementNumber = icd.agreementNumber?.also {
            // ET 52 Z 19 is declared 20 A but holds only digits; a shorter value would be silently blank padded and
            // rejected as 521901 ("contenu de la zone non numerique") by the insurer. The check-digit itself is not
            // verified here: annexe 6.8 names "modulo 97" without giving the operand, and the caller owns the value.
            // The value never appears in these messages: they surface in the 400 body and in the logs.
            require(it.length == Record52Description.AGREEMENT_NUMBER_LENGTH) {
                "agreementNumber (ET 52 Z 19) expected exactly ${Record52Description.AGREEMENT_NUMBER_LENGTH} " +
                    "digits, got ${it.length} characters"
            }
            require(it.all { c -> c in '0'..'9' }) {
                "agreementNumber (ET 52 Z 19) expected exactly ${Record52Description.AGREEMENT_NUMBER_LENGTH} " +
                    "digits, got a non digit character"
            }
        } ?: Record52Description.EMPTY_AGREEMENT_NUMBER

        val eidItem = icd.eidItem

        val nf4 = DecimalFormat("0000")

        var noSIS: String? = if (patient.ssin != null) patient.ssin else ""
        noSIS = noSIS!!.replace("[^0-9]".toRegex(), "")

        ws.write("2", recordNumber)
        ws.write("4", icd.codeNomenclature)
        ws.write("5", requiredDate(icd.dateCode, "items[].dateCode", "ET 52 Z 5"))
        ws.write("7", 0)
        ws.write("8a", noSIS)
        ws.write("14", 0)
        ws.write("15", providerIdentification(invoiceSender, icd))
        ws.write("19", agreementNumber)

        if (eidItem == null) {
            // Agreement number only: the identity zones keep their default. The zone descriptions make them
            // "facultative jusqu'a ce que la verification de l'identite ... devienne obligatoire" (p. 543, p. 544),
            // so this is the conformant record for a reading that did not happen - physiotherapists included.
            ws.write("3", 0)
            ws.write("17", 0)
            ws.writeFieldsWithCheckSum()
            return recordNumber + 1
        }

        val isManualEntry = eidItem.readType == EIDItem.READ_TYPE_MANUAL
        val isDeferredCase = isManualEntry && eidItem.manualEntryReason?.let { it in EIDItem.DEFERRED_REASONS } == true

        // Validate all required fields before writing to avoid partial record corruption
        require(eidItem.readType in EIDItem.VALID_READ_TYPES) {
            "readType must be one of 1 (chip), 2 (barcode), 3 (datamatrix), 4 (manual), A (electronic), got: ${eidItem.readType}"
        }
        require(eidItem.deviceType in EIDItem.VALID_DEVICE_TYPES) {
            "deviceType must be one of ${EIDItem.VALID_DEVICE_TYPES}, got: ${eidItem.deviceType}"
        }
        val manualEntryReasonValue = if (isManualEntry) {
            val reason = requireNotNull(eidItem.manualEntryReason) { "manualEntryReason is required when readType=4 (manual entry)" }
            require(reason in EIDItem.MANUAL_ENTRY_REASON_RANGE) { "manualEntryReason must be in range ${EIDItem.MANUAL_ENTRY_REASON_RANGE}, got: $reason" }
            reason
        } else 0

        if (eidItem.deviceType == EIDItem.DEVICE_TYPE_NONE) {
            require(manualEntryReasonValue == EIDItem.MANUAL_ENTRY_REASON_NO_ID_DOCUMENT) { "deviceType 0 (no identity document) is only allowed when manualEntryReason is ${EIDItem.MANUAL_ENTRY_REASON_NO_ID_DOCUMENT}, got: $manualEntryReasonValue" }
        }

        require(eidItem.vignetteReason in EIDItem.VIGNETTE_REASON_RANGE) { "vignetteReason must be a single digit (${EIDItem.VIGNETTE_REASON_RANGE}), got: ${eidItem.vignetteReason}" }
        if (eidItem.deviceType != EIDItem.DEVICE_TYPE_VIGNETTE) {
            require(eidItem.vignetteReason == 0) { "vignetteReason must be 0 when deviceType is not 7 (vignette), got: ${eidItem.vignetteReason}" }
        }
        val vignetteReason = if (eidItem.deviceType == EIDItem.DEVICE_TYPE_VIGNETTE) eidItem.vignetteReason else 0

        val validatedReadDate: Long?
        if (isDeferredCase) {
            require(eidItem.readDate == null && eidItem.readHour == 0) { "readDate and readHour must not be set for deferred cases (manualEntryReason in ${EIDItem.DEFERRED_REASONS})" }
            validatedReadDate = null
        } else {
            validatedReadDate = requireNotNull(eidItem.readDate) { "readDate is required when not in deferred case" }
            require(EIDItem.isValidReadHour(eidItem.readHour)) { "readHour must be a valid HHMM time (HH:00-23, MM:00-59), got: ${eidItem.readHour}" }
        }

        ws.write("3", manualEntryReasonValue)
        ws.write("6a", if (isDeferredCase) "00000000" else requiredDate(validatedReadDate, "items[].eidItem.readDate", "ET 52 Z 6a"))
        ws.write("9", eidItem.readType)
        ws.write("10", eidItem.deviceType)
        ws.write("11", vignetteReason)
        ws.write("12", if (isDeferredCase) "0000" else nf4.format(eidItem.readHour))
        ws.write("16", eidItem.readValue ?: "")
        ws.write("17", eidItem.justificationDocumentNumber)

        ws.writeFieldsWithCheckSum()

        return recordNumber+1
    }

    @Throws(IOException::class)
    fun writeRecordFooter(recordNumber: Int,
                          sender: InvoiceSender,
                          invoiceNumber: Long?,
                          treatmentReason: InvoicingTreatmentReasonCode,
                          invoiceRef: String,
                          patient: Patient,
                          insuranceCode: String,
                          codesNomenclature: List<Long>,
                          amount: Long,
                          fee: Long,
                          sup: Long,
                          magneticInvoice: Boolean,
                          admissionDate: Long?,
                          locationNihii: String?,
                          locationService: Int?
                    ): Int {
        val ws = WriterSession(writer, Record80Description)

        val creationDate = LocalDateTime.now(clock)
        val formattedCreationDate = creationDate.format(dtf)
        assert(formattedCreationDate.length == 8)

        var identificationNumber: String? = getInsurabilityIdentificationNumber(patient);
        var noSIS: String? = if (!patient.ssin.isNullOrBlank()) patient.ssin!!.replace("[^0-9]".toRegex(), "") else if (patient.ssin.isNullOrBlank() && !identificationNumber.isNullOrBlank()) identificationNumber else ""
        val nf11 = DecimalFormat("00000000000")
        val nf9 = DecimalFormat("000000000")


        ws.write("2", recordNumber)

        // ET 80 Z 7 must repeat ET 20 Z 7: reject 800712 (nature F, the whole invoice), "Contenu different de
        // celui dans l'ET 20 Z 7", carries NO exemption for the national unions 2, 4 and 5 - unlike 300712, 400712
        // and 500712 on the service records. writeRecordHeader writes 000 for the prefixes 2, 4 AND 5; this footer
        // only knew 2 and 5, so an OA 400 invoice left with ET 20 Z 7 = 000 and ET 80 Z 7 = 414.
        var affCode = insuranceCode

        if (affCode.startsWith("2") || affCode.startsWith("4") || affCode.startsWith("5")) {
            affCode = "000"
        }

        //Patient is hospitalized
        if(!locationNihii.isNullOrBlank()){
            ws.write("5", admissionDate)
            ws.write("13", locationService)
        }

        ws.write("7", affCode)
        ws.write("8a", noSIS)
        ws.write("9", if (patient.gender == Gender.male) 1 else 2)
        ws.write("10", 3)
        ws.write("14", sender.nihii.toString().padEnd(11, '0'))
        ws.write("15", "+00000000000")
        // ET 80 Z 17 must repeat ET 20 Z 17: reject 801712 (nature F, the whole invoice), "Contenu different de
        // celui dans l'ET 20 Z 17". Left unwritten the zone went out as 0000, right only for the reason Other.
        ws.write("17", treatmentReason.code)

        //Silly rules for this field
        val destCode = getDestCode(insuranceCode, sender)

        ws.write("18", destCode)
        ws.write("19", (if (amount >= 0) "+" else "-") + nf11.format(Math.abs(amount)))
        ws.write("20", (if(magneticInvoice) "00000000" else formattedCreationDate))
        ws.write("24", invoiceNumber)
        ws.write("27", (if (fee >= 0) "+" else "-") + nf9.format(Math.abs(fee)))
        ws.write("28", invoiceRef)
        ws.write("30", (if (sup >= 0) "+" else "-") + nf9.format(Math.abs(sup)))
        ws.write("32", (if (!patient.ssin.isNullOrBlank()) 1 else 0) )
        ws.write("38", "+00000000000")

        var cs = BigInteger.ZERO
        for (`val` in codesNomenclature) {
            cs = cs.add(BigInteger.valueOf(`val`))
        }
        val modulo = cs.mod(BigInteger.valueOf(97)).toLong()

        ws.write("98", if (modulo == 0L) 97 else modulo)

        ws.writeFieldsWithCheckSum()
        return recordNumber+1
    }

    @Throws(IOException::class)
    fun writeFileFooter(recordNumber: Int,
                        sender: InvoiceSender,
                        sendingNumber: Long?,
                        invoicingYear: Int?,
                        invoicingMonth: Int?,
                        codesNomenclature: List<Long>,
                        amount: Long?): Int {
        val ws = WriterSession(writer, Record90Description)

        val creationDate = LocalDateTime.now(clock)
        val formattedCreationDate = creationDate.format(dtf)

        assert(formattedCreationDate.length == 8)
        val nf = DecimalFormat("00000000000")

        ws.write("1", 90)
        ws.write("2", recordNumber)
        ws.write("7", sendingNumber)
        ws.write("14", sender.nihii.toString().padEnd(11, '0'))
        ws.write("15", "+00000000000")
        ws.write("19", (if ((amount ?: 0) >= 0) "+" else "-") + nf.format(Math.abs(amount!!)))
        ws.write("22", invoicingYear)
        ws.write("23", invoicingMonth)
        ws.write("27", sender.bce)
        ws.write("28", invoicingYear!! * 100 + invoicingMonth!!)
        ws.write("31", sender.bic)
        ws.write("36", sender.iban)

        var cs = BigInteger.ZERO
        for (`val` in codesNomenclature) {
            cs = cs.add(BigInteger.valueOf(`val`))
        }
        val modulo = cs.mod(BigInteger.valueOf(97)).toLong()
        ws.write("98", if (modulo == 0L) 97 else modulo)

        ws.writeFieldsWithCheckSum()

        return recordNumber+1
    }
}
