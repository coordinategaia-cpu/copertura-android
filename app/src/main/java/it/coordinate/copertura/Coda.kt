package it.coordinate.copertura

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/** Segnalazioni salvate nel telefono: restano qui finché il foglio non conferma di averle ricevute. */
object Coda {
    private const val FILE = "segnalazioni.json"
    private val blocco = Any()

    private fun file(ctx: Context) = File(ctx.filesDir, FILE)

    fun tutte(ctx: Context): List<JSONObject> {
        synchronized(blocco) {
            val f = file(ctx)
            if (!f.exists()) return emptyList()
            val arr = JSONArray(f.readText())
            return (0 until arr.length()).map { arr.getJSONObject(it) }
        }
    }

    private fun scrivi(ctx: Context, lista: List<JSONObject>) {
        val arr = JSONArray()
        lista.forEach { arr.put(it) }
        val tmp = File(ctx.filesDir, "$FILE.tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(file(ctx))
    }

    fun aggiungi(ctx: Context, s: JSONObject) = synchronized(blocco) {
        scrivi(ctx, tutte(ctx) + s.put("inviata", false))
    }

    fun inAttesa(ctx: Context) = tutte(ctx).count { !it.optBoolean("inviata") }

    /** Invia tutto ciò che è in attesa. Restituisce quante segnalazioni il foglio ha confermato. */
    fun invia(ctx: Context): Int {
        val daInviare = tutte(ctx).filter { !it.optBoolean("inviata") }
        if (daInviare.isEmpty()) return 0
        val corpo = JSONObject().put("segnalazioni", JSONArray().apply {
            daInviare.forEach { s -> put(JSONObject(s.toString()).apply { remove("inviata") }) }
        })
        val conn = URL(Config.ENDPOINT).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.instanceFollowRedirects = true   // Google risponde con un rinvio alla pagina del risultato
        conn.setRequestProperty("Content-Type", "text/plain;charset=utf-8")
        try {
            conn.outputStream.use { it.write(corpo.toString().toByteArray(Charsets.UTF_8)) }
            val risposta = JSONObject(conn.inputStream.bufferedReader().readText())
            if (!risposta.optBoolean("ok")) throw IllegalStateException(risposta.optString("errore", "Errore del foglio"))
            val ricevuti = risposta.optJSONArray("ricevuti") ?: JSONArray()
            val ids = (0 until ricevuti.length()).map { ricevuti.getString(it) }.toSet()
            synchronized(blocco) {
                scrivi(ctx, tutte(ctx).map { if (it.optString("id") in ids) it.put("inviata", true) else it })
            }
            return ids.size
        } finally {
            conn.disconnect()
        }
    }

    /** Affida l'invio ad Android: parte appena c'è rete, anche ad app chiusa. */
    fun programmaInvio(ctx: Context) {
        val richiesta = OneTimeWorkRequestBuilder<InvioWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("invio-segnalazioni", ExistingWorkPolicy.REPLACE, richiesta)
    }
}

class InvioWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result = try {
        Coda.invia(applicationContext)
        if (Coda.inAttesa(applicationContext) == 0) Result.success() else Result.retry()
    } catch (e: Exception) {
        Result.retry()
    }
}
