package it.coordinate.copertura

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.HttpURLConnection
import java.net.URL

object Config {
    /** Script Google che scrive nel foglio (lo stesso della web app). */
    const val ENDPOINT =
        "https://script.google.com/macros/s/AKfycbyJs5ZWSgHR813Dq_FB7PW7fmuM11Abt7TlOTi2HB8buFCZPWvD5hTfOAX7sjvFhY9L9w/exec"
    /** File di prova pubblicati con la web app, usati per misurare risposta e velocità. */
    const val BASE_MISURA = "https://coordinategaia-cpu.github.io/copertura/"
}

/** Misura della connessione dati: stessi campi della web app, così le colonne del foglio coincidono. */
data class MisuraDati(
    val misuraDati: String,
    val latenzaMs: Long? = null,
    val velocitaMbps: Double? = null,
    val stimaTelefono: String = ""
)

object Rete {
    private const val LIMITE_PING_MS = 5000
    private const val DURATA_DOWNLOAD_MS = 4000L

    fun connesso(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** Vero se la connessione attiva passa dalla rete mobile (non dal Wi-Fi). */
    fun suRetemobile(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
    }

    /** Da chiamare fuori dal thread principale: può durare fino a circa 9 secondi. */
    fun misura(ctx: Context): MisuraDati {
        if (!connesso(ctx)) return MisuraDati("Assenti (telefono senza connessione)")
        val stima = if (suRetemobile(ctx)) "Connesso su rete mobile" else "ATTENZIONE: connesso al Wi-Fi, misura non valida"
        val inizio = System.nanoTime()
        try {
            scarica("ping.txt", LIMITE_PING_MS, null)
        } catch (e: Exception) {
            return MisuraDati("Nessuna risposta entro ${LIMITE_PING_MS / 1000} secondi", stimaTelefono = stima)
        }
        val latenza = (System.nanoTime() - inizio) / 1_000_000
        var velocita: Double? = null
        try {
            val t0 = System.nanoTime()
            val byte = scarica("misura.bin", LIMITE_PING_MS, DURATA_DOWNLOAD_MS)
            val ms = (System.nanoTime() - t0) / 1_000_000.0
            if (ms > 0 && byte > 0) velocita = Math.round(byte * 8 / 1000.0 / ms * 100) / 100.0
        } catch (_: Exception) {
        }
        return MisuraDati("Presenti", latenza, velocita, stima)
    }

    /** Scarica un file senza cache; con [durataMax] si ferma allo scadere e restituisce i byte arrivati. */
    private fun scarica(file: String, timeoutMs: Int, durataMax: Long?): Long {
        val conn = URL(Config.BASE_MISURA + file + "?misura=" + System.currentTimeMillis())
            .openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.useCaches = false
        val fine = durataMax?.let { System.currentTimeMillis() + it }
        var totale = 0L
        try {
            if (conn.responseCode != 200) throw IllegalStateException("HTTP ${conn.responseCode}")
            conn.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    totale += n
                    if (fine != null && System.currentTimeMillis() > fine) break
                }
            }
        } finally {
            conn.disconnect()
        }
        return totale
    }
}
