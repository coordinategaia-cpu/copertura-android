package it.coordinate.copertura

import android.graphics.Color

/**
 * Giudizio su 5 livelli pensato per il lavoro sul campo: servono sia la VOCE sia i DATI
 * (app aziendali e invio di informazioni). Il livello finale è il peggiore tra radio e dati.
 *
 * Soglie usate (valori tipici dei tecnici di rete):
 *  4G/5G  RSRP: ≥ -80 ottimo · ≥ -90 buono · ≥ -100 sufficiente · ≥ -110 scarso · sotto assente
 *         SINR: ≥ 20 ottimo · ≥ 13 buono · ≥ 0 sufficiente · sotto scarso
 *  3G     segnale (RSCP): ≥ -85 buono · ≥ -95 sufficiente · ≥ -105 scarso · sotto assente (max "buono")
 *  2G     voce sì ma dati troppo lenti per le app: al massimo "scarso"
 *  Dati   assenti → assente · risposta > 1,5 s o < 0,5 Mbit/s → scarso · < 2 → sufficiente
 *         < 10 → buono · ≥ 10 Mbit/s con risposta ≤ 150 ms → ottimo
 */
enum class Livello(val etichetta: String, val colore: Int) {
    ASSENTE("Assente", Color.parseColor("#B3261E")),
    SCARSO("Scarso", Color.parseColor("#E65100")),
    SUFFICIENTE("Sufficiente", Color.parseColor("#F9A825")),
    BUONO("Buono", Color.parseColor("#7CB342")),
    OTTIMO("Ottimo", Color.parseColor("#1B7F3B"));

    fun minimo(altro: Livello) = if (altro.ordinal < ordinal) altro else this
}

data class Giudizio(
    val livello: Livello,
    val radio: Livello,
    val dati: Livello?,        // null = prova dati non fatta (o fatta sul Wi-Fi)
    val voce: String,
    val motivo: String
)

object Valutazione {

    private fun soglie(v: Int, ottimo: Int, buono: Int, sufficiente: Int, scarso: Int) = when {
        v >= ottimo -> Livello.OTTIMO
        v >= buono -> Livello.BUONO
        v >= sufficiente -> Livello.SUFFICIENTE
        v >= scarso -> Livello.SCARSO
        else -> Livello.ASSENTE
    }

    private fun daTacche(livello: Int?) = when (livello) {
        null, 0 -> Livello.ASSENTE
        1 -> Livello.SCARSO
        2 -> Livello.SUFFICIENTE
        3 -> Livello.BUONO
        else -> Livello.OTTIMO
    }

    fun voce(r: Radio): String = when {
        r.statoServizio.startsWith("Solo chiamate") -> "solo emergenza (SOS)"
        r.statoServizio == "In servizio" && r.tecnologia.isNotEmpty() -> "sì"
        else -> "no"
    }

    /** Giudizio sul solo segnale radio, con il motivo in parole semplici. */
    fun radio(r: Radio): Pair<Livello, String> {
        if (r.errore.isNotEmpty()) return Livello.ASSENTE to "lettura del segnale non riuscita"
        if (r.statoServizio.startsWith("Solo chiamate")) return Livello.ASSENTE to "solo chiamate di emergenza"
        if (r.statoServizio != "In servizio" || r.tecnologia.isEmpty()) return Livello.ASSENTE to "nessuna rete"
        return when {
            r.tecnologia.startsWith("4G") || r.tecnologia.startsWith("5G") -> {
                val perRsrp = r.rsrp?.let { soglie(it, -80, -90, -100, -110) } ?: daTacche(r.livello)
                val perSinr = r.sinr?.let { if (it >= 20) Livello.OTTIMO else if (it >= 13) Livello.BUONO else if (it >= 0) Livello.SUFFICIENTE else Livello.SCARSO }
                val l = perSinr?.let { perRsrp.minimo(it) } ?: perRsrp
                l to (if (perSinr != null && perSinr.ordinal < perRsrp.ordinal) "segnale forte ma disturbato (SINR basso)" else "${r.tecnologia}, segnale ${l.etichetta.lowercase()}")
            }
            r.tecnologia.startsWith("3G") -> {
                val l = (r.dbm?.let { soglie(it, -70, -85, -95, -105) } ?: daTacche(r.livello)).minimo(Livello.BUONO)
                l to "solo 3G"
            }
            r.tecnologia.startsWith("2G") ->
                (r.dbm?.let { soglie(it, -70, -85, -95, -105) } ?: daTacche(r.livello)).minimo(Livello.SCARSO) to
                    "solo 2G: voce sì, dati troppo lenti per le app"
            else -> daTacche(r.livello) to r.tecnologia
        }
    }

    /** Giudizio sulla prova dati; null se non è stata fatta o il telefono era sul Wi-Fi. */
    fun dati(m: MisuraDati?): Livello? {
        if (m == null || m.stimaTelefono.startsWith("ATTENZIONE")) return null
        if (m.misuraDati != "Presenti") return Livello.ASSENTE
        val lat = m.latenzaMs ?: return Livello.SCARSO
        val vel = m.velocitaMbps
        return when {
            lat > 1500 || (vel != null && vel < 0.5) -> Livello.SCARSO
            vel == null -> if (lat <= 300) Livello.SUFFICIENTE else Livello.SCARSO
            vel < 2 -> Livello.SUFFICIENTE
            vel < 10 -> Livello.BUONO
            lat <= 150 -> Livello.OTTIMO
            else -> Livello.BUONO
        }
    }

    fun complessiva(r: Radio, m: MisuraDati?): Giudizio {
        val (perRadio, motivoRadio) = radio(r)
        val perDati = dati(m)
        val voce = voce(r)
        var livello = perDati?.let { perRadio.minimo(it) } ?: perRadio
        var motivo = motivoRadio
        if (perDati == Livello.ASSENTE) {
            // voce sì ma niente dati: non si possono usare le app, però non è "assente"
            livello = if (voce == "sì") Livello.SCARSO else Livello.ASSENTE
            motivo = if (voce == "sì") "voce sì, dati no" else motivoRadio
        } else if (perDati != null && perDati.ordinal < perRadio.ordinal) {
            motivo = "dati lenti nonostante il segnale"
        }
        return Giudizio(livello, perRadio, perDati, voce, motivo)
    }
}
