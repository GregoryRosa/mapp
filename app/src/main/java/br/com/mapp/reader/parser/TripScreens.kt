package br.com.mapp.reader.parser

import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.TripEvent
import br.com.mapp.core.model.TripStage
import br.com.mapp.core.shift.TripMatcher

/**
 * Reconhece as telas DEPOIS da oferta: corrida aceita (indo buscar), passageiro a bordo, corrida
 * finalizada, corrida cancelada pelo passageiro e tela inicial — com o primeiro nome do passageiro
 * quando a tela mostra. Função pura, testável na JVM.
 * Compara sem acento e sem maiúsculas; o OCR às vezes cola as palavras ("Comofoiaviagem?",
 * "EncontrocomCaio").
 */
object TripScreens {
    // Uber (prints de 12 e 13/11/2026). Os demais são palpites para a 99/inDrive — a 99 na corrida
    // é lida pelo NinetyNineScreen (botões e navegação).
    private val finished = listOf(
        "comofoiaviagem", "avaliarusuario", "avaliarpassageiro", "comofoiacorrida", "avalieopassageiro",
        // 99 (print de 26/12/2026): "Como foi sua corrida com Eduarda?"
        "comofoisuacorrida",
    )
    private val accepted = listOf(
        "encontrocom", "acaminhodopassageiro", "buscarpassageiro", "iniciarviagem", "iniciarcorrida",
    )
    /**
     * Tela inicial sem corrida (Uber: "Procurando viagens"). O dono lembra de "procurando/pesquisando
     * corrida" (07/12/2026): as variações valem ("viage" pega viagem e viagens; "corrida", corridas).
     * "Procurando a próxima viagem" (fila) não casa — a palavra do meio quebra a sequência.
     */
    private val idle = listOf(
        "procurandoviage", "procurandocorrida", "pesquisandoviage", "pesquisandocorrida",
        "buscandoviage", "buscandocorrida", "encontrandoviage", "voceestaoffline",
        "findingtrips", "lookingfortrips", "searchingfortrips",
    )

    /**
     * Aviso de corrida cancelada pelo **passageiro** (pedido do dono, 07/12/2026: "quando é o usuário
     * que cancela, aparece uma mensagem na tela"). Singular de propósito: a página das taxas da Uber
     * tem "Viagens canceladas" (plural) e não é aviso.
     */
    private val cancelled = listOf(
        "viagemcancelada", "corridacancelada", "cancelouaviagem", "cancelouacorrida",
        "usuariocancelou", "passageirocancelou", "passageiracancelou", "clientecancelou",
        "canceladapelousuario", "canceladapelopassageiro", "canceladapelopassageira",
        "tripcanceled", "tripcancelled", "ridercanceled", "ridercancelled",
    )

    /** "Encontro com Caio Augusto" → caio (indo buscar). */
    private val pickupName = Regex("""encontro\s*com\b\s*([a-z]*)""")
    /** "Destino de Ana" → ana (passageiro a bordo). */
    private val dropoffName = Regex("""destino\s*de\b\s*([a-z]*)""")
    private val onlyLetters = Regex("""^[a-z]+""")

    /** Palavras que podem vir coladas depois do nome e não são nome. */
    private val notNames = setOf("de", "da", "do", "com", "min", "km")

    /**
     * [fromOcr] = texto da imagem (o que está visível). A tela inicial só vale na imagem: o texto da
     * Acessibilidade mistura a tela de fundo e pode ter "Procurando viagens" durante a corrida.
     */
    fun detect(lines: List<String>, fromOcr: Boolean = false, platform: Platform? = null): TripEvent? {
        if (lines.isEmpty()) return null
        val folded = lines.map { ParseUtils.fold(it) }
        val keys = folded.map { line -> line.filter { it.isLetterOrDigit() } }
        if (keys.any { k -> finished.any { k.contains(it) } }) return TripEvent(TripStage.FINISHED)
        // O aviso aparece por cima da tela da busca ("Encontro com <nome>" ainda atrás): ganha dela.
        if (keys.any { k -> cancelled.any { k.contains(it) } }) return TripEvent(TripStage.CANCELLED)
        nameAfter(folded, pickupName)?.let {
            return TripEvent(TripStage.ACCEPTED, it.ifEmpty { null }, screenKm(lines, folded.indexOfFirst(pickupName::containsMatchIn)))
        }
        if (keys.any { k -> accepted.any { k.contains(it) } }) return TripEvent(TripStage.ACCEPTED, km = screenKm(lines, -1))
        nameAfter(folded, dropoffName)?.let { name ->
            if (name.isNotEmpty()) {
                return TripEvent(TripStage.ON_TRIP, name, screenKm(lines, folded.indexOfFirst(dropoffName::containsMatchIn)))
            }
        }
        if (fromOcr && keys.any { k -> idle.any { k.contains(it) } }) return TripEvent(TripStage.IDLE)
        if (fromOcr && platform == Platform.NINETY_NINE && isNinetyNineIdle(keys)) return TripEvent(TripStage.IDLE)
        return null
    }

    /**
     * Tela inicial da 99: barra de baixo só com "Buscando" (online) ou "Conectar" (offline, 26/12/2026). A linha inteira tem de
     * ser a palavra, e a navegação da 99 ("Chegada prevista: 19:30") nunca é tela inicial.
     */
    private fun isNinetyNineIdle(keys: List<String>): Boolean =
        keys.any { it == "buscando" || it == "conectar" } && keys.none { it.contains("chegadaprevista") }

    /**
     * Distância até a busca/destino que a tela mostra ("2 min · 0,9 km"); ignora R$/km. Vale a que
     * está junto da frase ([phraseAt]: na linha dela ou até 3 acima) — com a navegação da Uber aberta
     * a 1ª distância da tela é a da próxima curva ("0.8 km"), não a da corrida. Sem frase, a 1ª.
     */
    private fun screenKm(lines: List<String>, phraseAt: Int): Double? {
        fun kmAt(i: Int): Double? = lines.getOrNull(i)
            ?.takeIf { '$' !in it && "/km" !in it.lowercase() }
            ?.let { ParseUtils.parseDistanceKm(it) }
        if (phraseAt >= 0) {
            for (i in phraseAt downTo maxOf(0, phraseAt - 3)) kmAt(i)?.let { return it }
        }
        return lines.indices.firstNotNullOfOrNull(::kmAt)
    }

    /**
     * Nome depois da frase: na mesma linha ou, se a linha acaba na frase, na seguinte.
     * null = frase não está na tela; "" = frase está, mas o nome não foi lido.
     */
    private fun nameAfter(folded: List<String>, phrase: Regex): String? {
        folded.forEachIndexed { i, line ->
            // "de"/"com" precisam terminar a palavra ("destino definido" não é "Destino de <nome>").
            val name = phrase.find(line)?.groupValues?.get(1) ?: return@forEachIndexed
            if (name.length >= 2 && name !in notNames) return name
            val next = folded.getOrNull(i + 1)?.trim()?.let { onlyLetters.find(it)?.value }
            return if (next != null && next.length >= 2 && next !in notNames) next else ""
        }
        return null
    }
}

/**
 * Transforma leituras da tela (texto e imagem, várias por segundo) em eventos únicos: avisa só
 * quando a etapa ou o passageiro muda. A etapa só é "esquecida" depois de [holdMs] sem aparecer;
 * a mesma etapa vista de novo depois disso é avisada de novo.
 *
 * Confirmação: em geral [confirm] leituras iguais seguidas (um quadro mal lido — "Ana" lida como
 * "Aria" — não vira corrida nova). Mas telas que passam rápido não podem se perder:
 * - "Como foi a viagem?" (frase fixa, sem nome) vale com uma leitura;
 * - troca de etapa lida uma vez e que some da tela antes da 2ª leitura (aceite ou início rápido,
 *   Waze por cima) vale assim mesmo. Nome diferente na MESMA etapa continua precisando de 2 leituras.
 * - tela inicial ([TripStage.IDLE]) precisa de 2 leituras e, vista sem parar, é avisada de novo a
 *   cada [idleRepeatMs] (fecha corrida que só pôde ser decidida depois).
 * - **tela inicial parada** (pedido do dono, 07/12/2026: cancelar a corrida só era visto na corrida
 *   seguinte): lida em [steadyReads]+ leituras seguidas por [steadyMs]+, sem nenhuma outra leitura no
 *   meio (outra tela da Uber, oferta, app de corrida fora da frente), é avisada na hora com
 *   [TripEvent.steady] — a Uber voltou a procurar viagens. Passar rápido por ela (abrir o perfil para
 *   ver as taxas) não fica parado.
 */
class TripStageTracker(
    private val holdMs: Long = 20_000L,
    private val confirm: Int = 2,
    private val idleRepeatMs: Long = 30_000L,
    private val steadyMs: Long = IDLE_STEADY_MS,
    private val steadyReads: Int = IDLE_STEADY_READS,
) {
    private var current: TripEvent? = null
    private var lastSeenAt = 0L
    private var publishedAt = 0L
    private var pending: TripEvent? = null
    private var pendingHits = 0
    private var pendingAt = 0L

    /** Sequência de leituras seguidas da tela inicial: desde quando, quantas, de que app e se já avisou parada. */
    private var idleRunFrom = 0L
    private var idleRunReads = 0
    private var idleRunPlatform: Platform? = null
    private var steadySent = false

    /** Há etapa lida uma vez esperando confirmação (vale ler a tela de novo logo). */
    val hasPending: Boolean get() = pending != null

    /** Último evento novo desta leitura (null = nada mudou). */
    fun onScreen(event: TripEvent?, now: Long): TripEvent? = read(event, now).lastOrNull()

    /**
     * [event] = o que esta leitura viu (null = nenhuma das telas, ou o app de corrida nem está na
     * frente). Devolve os eventos novos, em ordem.
     */
    fun read(event: TripEvent?, now: Long): List<TripEvent> {
        val out = ArrayList<TripEvent>(2)
        val steady = idleRun(event, now)
        val p = pending
        if (p != null && (event == null || !same(event, p))) {
            // A pendente não se repetiu: se era troca de etapa, a tela passou rápido — vale assim.
            pending = null
            if (now - pendingAt <= holdMs && flushable(p, active(now))) emit(p, now, out)
        }
        if (event == null) return out
        val cur = active(now)
        if (cur != null && matches(event, cur)) {
            lastSeenAt = now
            if (cur.stage == TripStage.IDLE) {
                // Parada agora: avisa na hora (uma vez por sequência); senão, repete a cada [idleRepeatMs].
                val firstSteady = steady && !steadySent
                if (firstSteady || now - publishedAt >= idleRepeatMs) {
                    if (steady) steadySent = true
                    publishedAt = now
                    out += cur.copy(steady = steady, platform = event.platform ?: cur.platform)
                }
            }
            return out
        }
        val q = pending
        if (q != null && same(event, q)) {
            pendingHits++
        } else {
            pending = event
            pendingHits = 1
        }
        pendingAt = now
        val needed = if (event.stage == TripStage.FINISHED) 1 else confirm
        if (pendingHits >= needed) {
            val confirmed = pending!!
            pending = null
            val isSteady = steady && confirmed.stage == TripStage.IDLE
            if (isSteady) steadySent = true
            emit(confirmed.copy(steady = isSteady), now, out)
        }
        return out
    }

    fun reset() {
        current = null
        pending = null
        idleRunReads = 0
        steadySent = false
    }

    /**
     * Conta a sequência de leituras da tela inicial. Qualquer outra leitura (outra etapa, ou null =
     * a imagem viu outra coisa / o app de corrida saiu da frente) quebra a sequência. true = parada.
     */
    private fun idleRun(event: TripEvent?, now: Long): Boolean {
        if (event?.stage != TripStage.IDLE) {
            idleRunReads = 0
            steadySent = false
            return false
        }
        if (idleRunReads == 0 || event.platform != idleRunPlatform) {
            idleRunFrom = now
            idleRunReads = 0
            idleRunPlatform = event.platform
            steadySent = false
        }
        idleRunReads++
        return idleRunReads >= steadyReads && now - idleRunFrom >= steadyMs
    }

    private fun active(now: Long): TripEvent? = current?.takeIf { now - lastSeenAt <= holdMs }

    private fun emit(e: TripEvent, now: Long, out: MutableList<TripEvent>) {
        current = e
        lastSeenAt = now
        publishedAt = now
        out += e
    }

    /** Lida uma vez só pode valer: troca de etapa (não nome diferente na mesma etapa), fora a tela inicial. */
    private fun flushable(p: TripEvent, cur: TripEvent?): Boolean =
        p.stage != TripStage.IDLE && (cur == null || cur.stage != p.stage)

    private fun same(a: TripEvent, b: TripEvent): Boolean = matches(a, b) && matches(b, a)

    /** [read] repete [known]? Leitura sem nome casa com qualquer nome da mesma etapa. */
    private fun matches(read: TripEvent, known: TripEvent): Boolean =
        read.stage == known.stage && (
            read.passenger == null ||
                (known.passenger != null && TripMatcher.sameName(read.passenger, known.passenger))
            )

    companion object {
        /**
         * Tela inicial parada: tempo mínimo da sequência. Com a imagem lendo a cada ~1,2 s (ou 4 s, quando
         * o texto já lê as ofertas) dá ~6–8 s depois de a Uber voltar a procurar.
         */
        const val IDLE_STEADY_MS = 6_000L

        /** Tela inicial parada: leituras seguidas mínimas (uma ou duas leituras soltas não bastam). */
        const val IDLE_STEADY_READS = 3
    }
}
