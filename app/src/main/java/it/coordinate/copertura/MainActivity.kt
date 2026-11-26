package it.coordinate.copertura

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telephony.TelephonyManager
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private val blu = Color.parseColor("#0D47A1")
    private val grigio = Color.parseColor("#5F6B7A")
    private val verde = Color.parseColor("#1B7F3B")
    private val arancio = Color.parseColor("#B35900")
    private val rosso = Color.parseColor("#B3261E")

    private val problemi = listOf(
        "Nessun segnale", "Solo chiamate di emergenza (SOS)", "Voce sì, internet no",
        "Internet molto lento", "Segnale intermittente", "Chiamate che cadono o disturbate",
        "Nessun problema (misura di controllo)"
    )
    private val luoghi = listOf("All'aperto", "Dentro un edificio", "Vicino all'apparato dell'impianto", "In auto")

    private val principale = Handler(Looper.getMainLooper())
    private lateinit var testoChi: TextView
    private lateinit var testoStato: TextView
    private lateinit var bottoneInvia: Button
    private lateinit var testoGps: TextView
    private lateinit var testoRadio: TextView
    private lateinit var barraLivello: LinearLayout
    private lateinit var testoLivello: TextView
    private lateinit var testoLivelloDettaglio: TextView
    private lateinit var sceltaImpianto: Spinner
    private lateinit var campoSimImpianto: EditText
    private lateinit var gruppoProblema: RadioGroup
    private lateinit var gruppoDove: RadioGroup
    private lateinit var campoNote: EditText
    private lateinit var bottoneSalva: Button
    private lateinit var testoStorico: TextView

    private var posizione: Location? = null
    private var ascoltoGps: LocationListener? = null
    private var aggiornaRadio: Runnable? = null
    private var salvataggioInCorso = false

    // ---------------------------------------------------------------- avvio

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Segnala copertura"
        setContentView(costruisciSchermata())
        chiediPermessi()
        if (profilo() == null) mostraProfilo()
        aggiornaStato()
    }

    override fun onResume() {
        super.onResume()
        if (permessiOk()) {
            avviaGps()
            avviaRadioLive()
        }
        inviaInBackground()
    }

    override fun onPause() {
        super.onPause()
        fermaGps()
        aggiornaRadio?.let { principale.removeCallbacks(it) }
    }

    private fun chiediPermessi() {
        val servono = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_PHONE_NUMBERS
        ).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (servono.isNotEmpty()) requestPermissions(servono.toTypedArray(), 1)
    }

    private fun permessiOk() =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (permessiOk()) {
            avviaGps()
            avviaRadioLive()
        } else {
            testoGps.text = "Servono i permessi di posizione e telefono: senza, l'app non può misurare il segnale."
            testoGps.setTextColor(rosso)
        }
        if (profilo() == null) mostraProfilo()
    }

    // ---------------------------------------------------------------- profilo (nome e SIM del telefono)

    private fun preferenze() = getSharedPreferences("profilo", MODE_PRIVATE)

    private fun profilo(): Pair<String, String>? {
        val p = preferenze()
        val nome = p.getString("nome", null) ?: return null
        val sim = p.getString("sim", null) ?: return null
        return nome to sim
    }

    @SuppressLint("MissingPermission", "HardwareIds")
    private fun numeroDalTelefono(): String = try {
        val tm = getSystemService(TelephonyManager::class.java)
        normalizza(tm?.line1Number ?: "")
    } catch (e: Exception) {
        ""
    }

    private fun normalizza(n: String) = n.replace(Regex("[\\s.\\-/]"), "").removePrefix("+39").removePrefix("0039")

    private fun mostraProfilo() {
        val attuale = profilo()
        val box = colonna(16)
        val nome = EditText(this).apply { hint = "Nome e cognome"; setText(attuale?.first ?: "") }
        val sim = EditText(this).apply {
            hint = "Numero della SIM di questo telefono"
            inputType = InputType.TYPE_CLASS_PHONE
            setText(attuale?.second ?: numeroDalTelefono())
        }
        box.addView(testo("Li inserisci una volta sola: vengono aggiunti a ogni misura.", 14f, grigio))
        box.addView(nome)
        box.addView(sim)
        val dialogo = AlertDialog.Builder(this)
            .setTitle("I tuoi dati")
            .setView(box)
            .setCancelable(attuale != null)
            .setPositiveButton("Salva", null)
            .create()
        dialogo.setOnShowListener {
            dialogo.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val n = nome.text.toString().trim()
                val s = normalizza(sim.text.toString())
                when {
                    n.isEmpty() -> nome.error = "Scrivi nome e cognome"
                    !Regex("^3\\d{8,9}$").matches(s) -> sim.error = "Cellulare italiano, es. 3401234567"
                    else -> {
                        preferenze().edit().putString("nome", n).putString("sim", s).apply()
                        aggiornaStato()
                        dialogo.dismiss()
                    }
                }
            }
        }
        dialogo.show()
    }

    // ---------------------------------------------------------------- GPS

    @SuppressLint("MissingPermission")
    private fun avviaGps() {
        if (ascoltoGps != null) return
        val lm = getSystemService(LocationManager::class.java) ?: return
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            testoGps.text = "GPS spento: attiva la Posizione nelle impostazioni del telefono."
            testoGps.setTextColor(rosso)
            return
        }
        testoGps.text = "Cerco la posizione… (senza rete può servire qualche minuto, meglio all'aperto)"
        testoGps.setTextColor(arancio)
        // tutti i metodi implementati: su Android 10 e precedenti non hanno un'implementazione di default
        val ascolto = object : LocationListener {
            override fun onLocationChanged(loc: Location) {
                val attuale = posizione
                // si tiene la più precisa, ma una posizione vecchia di oltre 30 s viene sostituita
                if (attuale == null || loc.accuracy <= attuale.accuracy || loc.time - attuale.time > 30_000) {
                    posizione = loc
                }
                mostraGps()
                aggiornaSalva()
            }
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Richiesto solo dalle versioni vecchie di Android")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        ascoltoGps = ascolto
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 0f, ascolto, Looper.getMainLooper())
    }

    private fun fermaGps() {
        ascoltoGps?.let { getSystemService(LocationManager::class.java)?.removeUpdates(it) }
        ascoltoGps = null
    }

    private fun mostraGps() {
        val p = posizione ?: return
        val buona = p.accuracy <= 30
        testoGps.text = (if (buona) "Posizione trovata" else "Posizione approssimativa, sto migliorando…") +
            "\n±${p.accuracy.toInt()} m · ${"%.6f".format(p.latitude)}, ${"%.6f".format(p.longitude)}"
        testoGps.setTextColor(if (buona) verde else arancio)
    }

    // ---------------------------------------------------------------- segnale in tempo reale

    private fun avviaRadioLive() {
        aggiornaRadio?.let { principale.removeCallbacks(it) }
        val giro = object : Runnable {
            override fun run() {
                thread {
                    val r = LettoreRadio.leggi(this@MainActivity)
                    principale.post {
                        testoRadio.text = "${r.descrizione()}\n${r.operatoreRete.ifEmpty { "Nessun operatore" }} · ${r.statoServizio}"
                        val livello = r.livello
                        testoRadio.setTextColor(
                            when {
                                r.errore.isNotEmpty() || livello == null || livello == 0 -> rosso
                                livello <= 2 -> arancio
                                else -> verde
                            }
                        )
                        val (l, motivo) = Valutazione.radio(r)
                        mostraLivello(l, "Voce: ${Valutazione.voce(r)} · $motivo\nStima dal segnale: la prova dei dati si fa con \"Misura e salva\"")
                    }
                }
                principale.postDelayed(this, 3000)
            }
        }
        aggiornaRadio = giro
        principale.post(giro)
    }

    private fun mostraLivello(l: Livello, dettaglio: String) {
        for (i in 0 until barraLivello.childCount) {
            val pezzo = barraLivello.getChildAt(i)
            (pezzo.background as GradientDrawable).setColor(if (i <= l.ordinal) l.colore else Color.parseColor("#E3E7EC"))
        }
        testoLivello.text = l.etichetta.uppercase()
        testoLivello.setTextColor(l.colore)
        testoLivelloDettaglio.text = dettaglio
    }

    // ---------------------------------------------------------------- salvataggio

    private fun aggiornaSalva() {
        val scelto = gruppoProblema.checkedRadioButtonId != -1
        bottoneSalva.isEnabled = scelto && !salvataggioInCorso
        bottoneSalva.text = when {
            salvataggioInCorso -> "Misuro segnale e connessione…"
            !scelto -> "Scegli il problema"
            posizione == null -> "Salva senza posizione"
            else -> "Misura e salva"
        }
    }

    private fun salva() {
        val prof = profilo() ?: return mostraProfilo()
        if (posizione == null) {
            AlertDialog.Builder(this)
                .setMessage("La posizione non è ancora stata trovata. Salvare lo stesso? Scrivi nelle note dove ti trovi.")
                .setPositiveButton("Salva") { _, _ -> eseguiSalvataggio(prof) }
                .setNegativeButton("Aspetto", null)
                .show()
        } else {
            eseguiSalvataggio(prof)
        }
    }

    private fun eseguiSalvataggio(prof: Pair<String, String>) {
        val problema = findViewById<RadioButton>(gruppoProblema.checkedRadioButtonId)?.text?.toString() ?: return
        val dove = findViewById<RadioButton>(gruppoDove.checkedRadioButtonId)?.text?.toString() ?: ""
        val impianto = sceltaImpianto.selectedItemPosition.takeIf { it > 0 }?.let { sceltaImpianto.selectedItem.toString() } ?: ""
        val simImpianto = normalizza(campoSimImpianto.text.toString())
        val note = campoNote.text.toString().trim()
        val pos = posizione
        val quando = Instant.now()
        salvataggioInCorso = true
        aggiornaSalva()

        thread {
            val radio = LettoreRadio.leggi(this)
            val misura = Rete.misura(this)
            val giudizio = Valutazione.complessiva(radio, misura)
            val s = JSONObject()
                .put("id", UUID.randomUUID().toString())
                .put("dataOra", quando.toString())
                .put("fonte", "App Android " + versione())
                .put("nome", prof.first).put("sim", prof.second).put("operatore", "Vodafone")
                .put("lat", pos?.let { "%.6f".format(java.util.Locale.ROOT, it.latitude).toDouble() } ?: "")
                .put("lng", pos?.let { "%.6f".format(java.util.Locale.ROOT, it.longitude).toDouble() } ?: "")
                .put("precisione", pos?.accuracy?.toInt() ?: "")
                .put("problema", problema).put("dove", dove).put("note", note)
                .put("impianto", impianto).put("simImpianto", simImpianto)
                // tacche e rete misurate dal telefono, non scelte dal tecnico
                .put("tacche", radio.livello ?: "").put("rete", radio.tecnologia)
                .put("misuraDati", misura.misuraDati).put("latenzaMs", misura.latenzaMs ?: "")
                .put("velocitaMbps", misura.velocitaMbps ?: "").put("stimaTelefono", misura.stimaTelefono)
                .put("statoServizio", radio.statoServizio)
                .put("operatoreRete", listOf(radio.operatoreRete, radio.codiceOperatore).filter { it.isNotEmpty() }.joinToString(" "))
                .put("tecnologia", radio.tecnologia).put("livello", radio.livello ?: "")
                .put("dbm", radio.dbm ?: "").put("rsrp", radio.rsrp ?: "").put("rsrq", radio.rsrq ?: "")
                .put("sinr", radio.sinr ?: "").put("rssi", radio.rssi ?: "")
                .put("cellId", radio.cellId ?: "").put("stazione", radio.stazione ?: "").put("pci", radio.pci ?: "")
                .put("areaCode", radio.areaCode ?: "").put("canale", radio.canale ?: "").put("banda", radio.banda)
                .put("celleVicine", radio.celleVicine)
                .put("modelloTelefono", "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
                .put("erroreRadio", radio.errore)
                .put("valutazione", giudizio.livello.etichetta)
                .put("voce", giudizio.voce)
                .put("valutazioneDati", giudizio.dati?.etichetta ?: "Non misurati")
                .put("motivoValutazione", giudizio.motivo)
            Coda.aggiungi(this, s)
            val inviate = try {
                if (Rete.connesso(this)) Coda.invia(this) else 0
            } catch (e: Exception) {
                0
            }
            if (Coda.inAttesa(this) > 0) Coda.programmaInvio(this)

            principale.post {
                salvataggioInCorso = false
                gruppoProblema.clearCheck()
                gruppoDove.clearCheck()
                campoNote.setText("")
                aggiornaSalva()
                aggiornaStato()
                val esito = if (inviate > 0) "Salvata e inviata ✓" else "Salvata nel telefono: verrà inviata appena c'è rete"
                val datiTesto = giudizio.dati?.etichetta?.lowercase() ?: "non misurati"
                mostraLivello(giudizio.livello, "Voce: ${giudizio.voce} · Dati: $datiTesto · ${giudizio.motivo}")
                AlertDialog.Builder(this)
                    .setTitle(esito)
                    .setMessage(
                        "VALUTAZIONE: ${giudizio.livello.etichetta.uppercase()}\n" +
                            "Voce: ${giudizio.voce} · Dati: $datiTesto\n" +
                            "(${giudizio.motivo})\n\n" +
                            "Segnale: ${radio.descrizione()}\n" +
                            "Servizio: ${radio.statoServizio}\n" +
                            "Dati: ${misura.misuraDati}" +
                            (misura.latenzaMs?.let { " · risposta $it ms" } ?: "") +
                            (misura.velocitaMbps?.let { " · $it Mbit/s" } ?: "") +
                            (if (misura.stimaTelefono.startsWith("ATTENZIONE")) "\n${misura.stimaTelefono}" else "")
                    )
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
    }

    private fun versione(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (e: Exception) {
        ""
    }

    // ---------------------------------------------------------------- invio e storico

    private fun inviaInBackground() {
        thread {
            try {
                if (Rete.connesso(this)) Coda.invia(this)
            } catch (_: Exception) {
            }
            if (Coda.inAttesa(this) > 0) Coda.programmaInvio(this)
            principale.post { aggiornaStato() }
        }
    }

    private fun aggiornaStato() {
        val p = profilo()
        testoChi.text = p?.let { "${it.first} · ${it.second}" } ?: "Profilo non impostato"
        val attesa = Coda.inAttesa(this)
        testoStato.text = if (attesa > 0) "$attesa misure in attesa di invio" else "Tutto inviato ✓"
        testoStato.setTextColor(if (attesa > 0) arancio else verde)
        bottoneInvia.visibility = if (attesa > 0) View.VISIBLE else View.GONE
        val formato = DateTimeFormatter.ofPattern("dd/MM HH:mm").withZone(ZoneId.systemDefault())
        val ultime = Coda.tutte(this).takeLast(10).reversed()
        testoStorico.text = if (ultime.isEmpty()) "Nessuna misura ancora." else ultime.joinToString("\n\n") { s ->
            val quando = try { formato.format(Instant.parse(s.optString("dataOra"))) } catch (e: Exception) { "" }
            val dove = s.optString("impianto").ifEmpty { "${s.opt("lat")}, ${s.opt("lng")}" }
            val segnale = listOfNotNull(
                s.optString("tecnologia").ifEmpty { null },
                s.optString("rsrp").ifEmpty { s.optString("dbm") }.ifEmpty { null }?.let { "$it dBm" }
            ).joinToString(" ")
            "$quando · ${s.optString("problema")}\n$dove · $segnale · " +
                (if (s.optBoolean("inviata")) "inviata" else "IN ATTESA")
        }
    }

    // ---------------------------------------------------------------- interfaccia

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun colonna(padding: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
    }

    private fun testo(t: String, size: Float = 16f, colore: Int = Color.BLACK, grassetto: Boolean = false) =
        TextView(this).apply {
            text = t
            textSize = size
            setTextColor(colore)
            if (grassetto) setTypeface(typeface, Typeface.BOLD)
        }

    private fun scheda(titolo: String, vararg contenuto: View): LinearLayout = colonna(14).apply {
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(12).toFloat()
            setStroke(dp(1), Color.parseColor("#CFD6DF"))
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) }
        addView(testo(titolo.uppercase(), 13f, grigio, true))
        contenuto.forEach { addView(it) }
    }

    private fun gruppo(voci: List<String>) = RadioGroup(this).apply {
        voci.forEach { v ->
            addView(RadioButton(this@MainActivity).apply {
                id = View.generateViewId()
                text = v
                textSize = 17f
                setPadding(dp(4), dp(10), dp(4), dp(10))
            })
        }
    }

    private fun costruisciSchermata(): View {
        val radice = colonna(16)
        radice.setBackgroundColor(Color.parseColor("#F4F6F9"))

        val testata = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        testoChi = testo("", 14f, grigio)
        testata.addView(testoChi, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        testata.addView(Button(this).apply { text = "Profilo"; setOnClickListener { mostraProfilo() } })
        radice.addView(testata)

        val riga = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        testoStato = testo("", 14f, verde, true)
        bottoneInvia = Button(this).apply {
            text = "Invia ora"
            setOnClickListener {
                Toast.makeText(this@MainActivity, "Invio in corso…", Toast.LENGTH_SHORT).show()
                inviaInBackground()
            }
        }
        riga.addView(testoStato, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        riga.addView(bottoneInvia)
        radice.addView(riga)

        testoGps = testo("In attesa dei permessi…", 15f, grigio)
        radice.addView(scheda("Posizione", testoGps))

        barraLivello = LinearLayout(this).apply {
            for (i in 0 until 5) {
                addView(View(this@MainActivity).apply {
                    background = GradientDrawable().apply { setColor(Color.parseColor("#E3E7EC")); cornerRadius = dp(4).toFloat() }
                }, LinearLayout.LayoutParams(0, dp(22), 1f).apply { marginEnd = if (i < 4) dp(4) else 0 })
            }
        }
        testoLivello = testo("…", 26f, grigio, true)
        testoLivelloDettaglio = testo("", 14f, grigio)
        radice.addView(scheda("Qualità per voce e dati", barraLivello, testoLivello, testoLivelloDettaglio))

        testoRadio = testo("Lettura del segnale…", 16f, grigio, true)
        radice.addView(scheda("Segnale misurato (si aggiorna ogni 3 secondi)", testoRadio))

        sceltaImpianto = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                resources.getStringArray(R.array.impianti)
            )
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    campoSimImpianto.visibility = if (pos > 0) View.VISIBLE else View.GONE
                }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }
        campoSimImpianto = EditText(this).apply {
            hint = "Numero SIM installata nell'impianto (se c'è)"
            inputType = InputType.TYPE_CLASS_PHONE
            visibility = View.GONE
        }
        radice.addView(scheda("Sito (impianto o zona)", sceltaImpianto, campoSimImpianto))

        gruppoProblema = gruppo(problemi).apply { setOnCheckedChangeListener { _, _ -> aggiornaSalva() } }
        radice.addView(scheda("Problema *", gruppoProblema))

        gruppoDove = gruppo(luoghi)
        radice.addView(scheda("Dove ti trovi", gruppoDove))

        campoNote = EditText(this).apply { hint = "Note facoltative"; minLines = 2 }
        radice.addView(scheda("Note", campoNote))

        bottoneSalva = Button(this).apply {
            textSize = 18f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply { setColor(blu); cornerRadius = dp(12).toFloat() }
            setPadding(dp(12), dp(16), dp(12), dp(16))
            setOnClickListener { salva() }
        }
        radice.addView(bottoneSalva, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })

        testoStorico = testo("", 14f)
        radice.addView(scheda("Ultime misure", testoStorico))

        aggiornaSalva()
        return ScrollView(this).apply { addView(radice) }
    }
}
