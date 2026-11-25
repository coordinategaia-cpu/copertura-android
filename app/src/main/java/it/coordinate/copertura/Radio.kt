package it.coordinate.copertura

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.CellSignalStrengthNr
import android.telephony.CellIdentityNr
import android.telephony.ServiceState
import android.telephony.TelephonyManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Fotografia del segnale radio in un istante: i valori che servono ai tecnici Vodafone. */
data class Radio(
    val statoServizio: String = "",
    val operatoreRete: String = "",
    val codiceOperatore: String = "",
    val tecnologia: String = "",
    val livello: Int? = null,       // 0-4: le "tacche" calcolate da Android
    val dbm: Int? = null,
    val rsrp: Int? = null,
    val rsrq: Int? = null,
    val sinr: Int? = null,
    val rssi: Int? = null,
    val cellId: Long? = null,
    val stazione: Long? = null,     // eNB (4G) o gNB (5G): l'antenna fisica
    val pci: Int? = null,
    val areaCode: Int? = null,      // TAC (4G/5G) o LAC (2G/3G)
    val canale: Int? = null,        // EARFCN / UARFCN / ARFCN / NR-ARFCN
    val banda: String = "",
    val celleVicine: Int = 0,
    val errore: String = ""
) {
    /** Riga breve per lo schermo del tecnico. */
    fun descrizione(): String {
        if (errore.isNotEmpty()) return errore
        val parti = mutableListOf<String>()
        parti += if (tecnologia.isNotEmpty()) tecnologia else "Nessuna cella"
        livello?.let { parti += "$it/4 tacche" }
        rsrp?.let { parti += "RSRP $it dBm" } ?: dbm?.let { parti += "$it dBm" }
        sinr?.let { parti += "SINR $it dB" }
        cellId?.let { parti += "cella $it" }
        return parti.joinToString(" · ")
    }
}

object LettoreRadio {

    private val esecutore = Executors.newSingleThreadExecutor()

    /** Chiede al modem dati freschi (Android 10+) e poi legge la cella a cui il telefono è agganciato. */
    @SuppressLint("MissingPermission")
    fun leggi(ctx: Context): Radio {
        val tm = ctx.getSystemService(TelephonyManager::class.java)
            ?: return Radio(errore = "Telefono senza modem")
        return try {
            val celle = celleAggiornate(tm)
            val servente = celle.firstOrNull { it.isRegistered }
            val base = Radio(
                statoServizio = statoServizio(tm),
                operatoreRete = tm.networkOperatorName ?: "",
                codiceOperatore = tm.networkOperator ?: "",
                celleVicine = celle.count { !it.isRegistered }
            )
            if (servente == null) base else daCella(base, servente)
        } catch (e: SecurityException) {
            Radio(errore = "Permesso negato: consenti posizione e telefono nelle impostazioni dell'app")
        } catch (e: Exception) {
            Radio(errore = "Lettura non riuscita: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun celleAggiornate(tm: TelephonyManager): List<CellInfo> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val fatto = CountDownLatch(1)
            var risultato: List<CellInfo>? = null
            tm.requestCellInfoUpdate(esecutore, object : TelephonyManager.CellInfoCallback() {
                override fun onCellInfo(cellInfo: MutableList<CellInfo>) {
                    risultato = cellInfo
                    fatto.countDown()
                }
                override fun onError(errorCode: Int, detail: Throwable?) {
                    fatto.countDown()
                }
            })
            fatto.await(4, TimeUnit.SECONDS)
            risultato?.let { return it }
        }
        return tm.allCellInfo ?: emptyList()
    }

    @SuppressLint("MissingPermission")
    private fun statoServizio(tm: TelephonyManager): String = try {
        when (tm.serviceState?.state) {
            ServiceState.STATE_IN_SERVICE -> "In servizio"
            ServiceState.STATE_EMERGENCY_ONLY -> "Solo chiamate di emergenza"
            ServiceState.STATE_OUT_OF_SERVICE -> "Fuori servizio"
            ServiceState.STATE_POWER_OFF -> "Radio spenta (modalità aereo?)"
            else -> "Sconosciuto"
        }
    } catch (e: SecurityException) {
        "Non disponibile"
    }

    // Android usa il valore massimo per dire "non disponibile" (CellInfo.UNAVAILABLE, solo da Android 10)
    private fun v(x: Int): Int? = if (x == Int.MAX_VALUE) null else x
    private fun v(x: Long): Long? = if (x == Long.MAX_VALUE) null else x

    private fun bande(b: IntArray?): String = b?.takeIf { it.isNotEmpty() }?.joinToString("/") { "B$it" } ?: ""

    private fun daCella(base: Radio, c: CellInfo): Radio = when {
        c is CellInfoLte -> {
            val id = c.cellIdentity
            val s = c.cellSignalStrength
            val ci = v(id.ci)?.toLong()
            base.copy(
                tecnologia = "4G (LTE)",
                livello = s.level, dbm = v(s.dbm),
                rsrp = v(s.rsrp), rsrq = v(s.rsrq), sinr = v(s.rssnr),
                rssi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) v(s.rssi) else null,
                cellId = ci, stazione = ci?.shr(8),
                pci = v(id.pci), areaCode = v(id.tac), canale = v(id.earfcn),
                banda = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) bande(id.bands) else ""
            )
        }
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && c is CellInfoNr -> {
            val id = c.cellIdentity as CellIdentityNr
            val s = c.cellSignalStrength as CellSignalStrengthNr
            val nci = v(id.nci)
            base.copy(
                tecnologia = "5G (NR)",
                livello = s.level, dbm = v(s.dbm),
                rsrp = v(s.ssRsrp), rsrq = v(s.ssRsrq), sinr = v(s.ssSinr),
                cellId = nci, stazione = nci?.shr(12),
                pci = v(id.pci), areaCode = v(id.tac), canale = v(id.nrarfcn),
                banda = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                    id.bands.takeIf { it.isNotEmpty() }?.joinToString("/") { "n$it" } ?: "" else ""
            )
        }
        c is CellInfoWcdma -> {
            val id = c.cellIdentity
            val s = c.cellSignalStrength
            base.copy(
                tecnologia = "3G (UMTS)",
                livello = s.level, dbm = v(s.dbm),
                cellId = v(id.cid)?.toLong(), stazione = v(id.cid)?.toLong()?.and(0xFFFFL),
                pci = v(id.psc), areaCode = v(id.lac), canale = v(id.uarfcn)
            )
        }
        c is CellInfoGsm -> {
            val id = c.cellIdentity
            val s = c.cellSignalStrength
            base.copy(
                tecnologia = "2G (GSM)",
                livello = s.level, dbm = v(s.dbm),
                cellId = v(id.cid)?.toLong(), areaCode = v(id.lac), canale = v(id.arfcn)
            )
        }
        else -> base.copy(tecnologia = "Altro (${c.javaClass.simpleName})")
    }
}
