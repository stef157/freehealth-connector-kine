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

package org.taktik.freehealth.middleware.format.efact.segments

import java.util.LinkedHashMap

object Record20Description : RecordOrSegmentDescription() {
    /** ET 20 Z 42-45 when the network was not consulted: forty-eight zeroes (instructions, p. 275). */
    const val EMPTY_NETWORK_REFERENCE = "000000000000000000000000000000000000000000000000"

    /** Length of the paymentApproval the MDA returns, i.e. of the 32 A part of ET 20 Z 42-45. */
    const val PAYMENT_APPROVAL_LENGTH = 32

    private val ZONE_DESCRIPTIONS_BY_ZONE = LinkedHashMap<String, ZoneDescription>(50)

    override val zoneDescriptionsByZone: Map<String, ZoneDescription>
        get() = ZONE_DESCRIPTIONS_BY_ZONE

    init {
        var pos = 1

        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "1,", "EnregistrementDeType20", "recordType", "N", pos, 2, "20")
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "2", "NumeroDordreDeLenregistrement", null, "N", pos, 6)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "3", "AutorisationTiersPayant", null, "N", pos, 1)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "4", "HeureDadmission", null, "N", pos, 7)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "5", "DateDadmission", null, "N", pos, 8)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "6a", "DateDeSortiePartie1", null, "N", pos, 4)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "6b", "DateDeSortiePartie2", null, "N", pos, 4)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "7", "NumeroMutualiteDaffiliation", null, "N", pos, 3)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "8a,8b", "IdentificationBeneficiairePartie1et2", null, "N", pos, 13)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "9", "SexeBeneficiaire", null, "N", pos, 1)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "10", "TypeFacture", null, "N", pos, 1)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "11", "TypeDeFacturation", null, "N", pos, 1)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "12", "Reserve", null, "N", pos, 1)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "13", "Service721Bis", null, "N", pos, 3)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "14", "NumeroDeLetablissementQuiFacture", null, "N", pos, 12)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "15", "EtablissementDeSejour", null, "N", pos, 12)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "16", "CodeLeveeDelaiDePrescription", null, "N", pos, 1)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "17", "CausesDuTraitement", null, "N", pos, 4)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "18", "NumeroMutualiteDeDestination", null, "N", pos, 3)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "19", "NumeroDadmission", null, "N", pos, 12)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "20,21", "DateAccordTraitementPartie1et2", null, "N", pos, 8)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "22", "HeureDeSortie", null, "N", pos, 5)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "23", "Reserve", null, "N", pos, 2)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "24,25", "NumeroDeLaFactureIndividuellePartie1et2", null, "N", pos, 12)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "26", "ApplicationFranchiseSociale", null, "N", pos, 1)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "27", "Ct1Ct2", "ct1ct2", "N", pos, 10)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "28", "ReferenceDeLetablissement", "reference", "A", pos, 25)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "29,30,31", "NumeroDeFacturePrecedentePartie1_2et3", null, "N", pos, 12)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "32", "FlagIdentificationDuBeneficiaire", "recipientIdentifierFlag", "N", pos, 1)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "33", "Reserve", null, "N", pos, 1)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "34,35,36", "NumeroEnvoiPrecedentPartie1_2et3", null, "N", pos, 3)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "37", "NumeroMutualiteFacturationPrecedente", null, "N", pos, 3)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "38,39", "ReferenceMutualiteNumeroDeCompteFinancierAPartie1et2", null, "A", pos, 22)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "40", "Reserve", null, "N", pos, 2)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "41", "AnneeEtMoisDeFacturationPrecedente", "previousInvoicingYearMonth", "N", pos, 6)
        // ET 20 Z 42-43-44-45, positions 213-260. The instructions de facturation electronique (edition 2021,
        // p. 275) declare it 48 A = 32 A + 10 N + 2 N + 1 N + 3 N, and annexe 26.2 (p. 202) names the content:
        // "Donnees de reference reseau | N° engagement de paiement (MDA)". The 32 alphanumerical positions hold
        // the paymentApproval an insurer returns on the MemberData insurability period, often a hexadecimal digest and
        // not always (#117: any printable ASCII character, instructions p. 71 and p. 13), so
        // the zone cannot be numerical: Zone routes N through Long.valueOf, which refuses anything but digits and
        // overflows past 19 of them. It was forced to N only to obtain zero filling, which p. 275 does require
        // ("le contenu de cette zone est egal a zero" when nothing was engaged) - hence the explicit all-zero
        // default value, which keeps every invoice byte for byte identical instead of blank filling 48 positions.
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "42,43a,43b,44,45", "DonneesDeReferenceReseauOuCarteSisPartie1_2_3_4et5", null, "A", pos, 48, EMPTY_NETWORK_REFERENCE)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "46", "Reserve", null, "N", pos, 1)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "47", "Date de facturation", null, "N", pos, 8)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "48", "Reserve", null, "N", pos, 1)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "49,50,51", "ReferenceMutualiteNumeroCompteFinancierBPartie1_2et3", null, "A", pos, 22)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "52", "Reserve", null, "N", pos, 12)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "53", "DateDebutAssurabilite", "insurabilityStartDate", "N", pos, 8)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "54a,54b", "DateFinAssurabilite", "insurabilityEndDate", "N", pos, 8)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "55", "DateCommunicationInformation", null, "N", pos, 8)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "56", "MafAnneeEnCours", null, "N", pos, 4)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "57", "MafAnneeEnCours1", null, "N", pos, 4)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "58", "MafAnneeEnCours2", null, "N", pos, 4)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "59", "Reserve", null, "N", pos, 6)
        pos = register(ZONE_DESCRIPTIONS_BY_ZONE, "98", "Reserve", null, "N", pos, 2)
              register(ZONE_DESCRIPTIONS_BY_ZONE, "99", "Chiffres de controle de l'enregistrement", null, "N", pos, 2, null, true)
    }

}
