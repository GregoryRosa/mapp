package br.com.mapp.core.nav

import br.com.mapp.core.geo.StreetFraming
import br.com.mapp.core.geo.StreetView
import br.com.mapp.core.geo.StreetZoom
import br.com.mapp.core.model.GeoPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Posição do GPS com o rumo (graus, 0 = norte) e a velocidade (m/s) quando o aparelho informa. */
data class MoveFix(val point: GeoPoint, val bearing: Double?, val speed: Double?, val at: Long)

/**
 * Onde tirar a foto da próxima rua: [turnPoint] = esquina estimada; [lookFrom] = ponto pedido ao Street View
 * (dentro da rua nova, ou antes da esquina quando o lado não é conhecido); [heading] = rumo da rua nova (ou o
 * rumo do carro, olhando a esquina de frente, quando [ahead]).
 */
data class StreetShot(val turnPoint: GeoPoint, val lookFrom: GeoPoint, val heading: Double, val ahead: Boolean)

/** Como buscar a foto da manobra ([NextStreet.fetchMode]). */
enum class NextFetch {
    /** Esquina estimada pelo GPS + rumo ([NextStreet.plan]). */
    PRECISE,

    /** A rua da instrução pelo nome, pelo Geocoder perto da esquina estimada ou de onde o motorista está. */
    BY_NAME,

    /** Ainda não: falta a posição, ou o rumo de quem acabou de ligar o GPS perto da curva. */
    WAIT,

    /** Sem foto ("siga em frente"). */
    NONE,
}

/** Câmera da foto da próxima rua: rumo, inclinação para baixo e campo de visão (os do Card). */
data class NextCamera(val heading: Double, val pitchDown: Int, val fov: Int)

/** De onde veio a leitura da tela da navegação. */
enum class NavSource(val label: String) { TREE("texto"), IMAGE("imagem") }

/**
 * Uma leitura da tela da navegação. [app] null = nenhum app de navegação na frente (a foto some).
 * [instruction] null com [app] = o app está na tela mas a manobra não foi lida ([sample] = textos vistos, só
 * para o Registro).
 */
data class NavReading(
    val app: NavApp?,
    val instruction: NavInstruction?,
    val source: NavSource?,
    val at: Long,
    val sample: List<String> = emptyList(),
)

/**
 * Canal entre o leitor (Acessibilidade) e a foto da próxima rua no copiloto. [wanted] = o copiloto quer a
 * leitura (opção ligada + chave do Google): sem isso o leitor nem olha a navegação.
 */
object NavTurns {
    @Volatile
    var wanted: Boolean = false

    /**
     * **Teste** (Ajustes → Foto da próxima rua → *Testar com o Google Maps*, pedido do dono em 09/12/2026): até
     * esta hora o leitor lê a navegação mesmo com o copiloto parado e sem jornada, e a foto sai na hora, sem
     * precisar andar ([NextStreet.fetchMode] com `test`). 0 = sem teste.
     */
    @Volatile
    var testUntil: Long = 0L

    /** Duração do teste. */
    const val TEST_MS = 5 * 60_000L

    fun testing(now: Long): Boolean = now < testUntil

    /** O leitor olha a navegação agora? Teste ligado, ou a opção ligada ([wanted]) com o copiloto ligado. */
    fun reads(now: Long, copilotOn: Boolean): Boolean = testing(now) || (wanted && copilotOn)

    /** Tempo que falta do teste: "4:05" (null = sem teste). */
    fun testLeft(now: Long, until: Long = testUntil): String? {
        val left = until - now
        if (left <= 0L) return null
        val seconds = (left + 999) / 1000
        return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
    }

    private val _reading = MutableStateFlow<NavReading?>(null)
    val reading: StateFlow<NavReading?> = _reading.asStateFlow()

    fun publish(reading: NavReading) {
        _reading.value = reading
    }
}

/** Tamanho da foto no canto da tela (Ajustes → Foto da próxima rua): fração da largura da tela. */
enum class NextStreetSize(val id: String, val label: String, val widthFraction: Double) {
    // Quatro tamanhos (pedido do dono, 09/12/2026): 30, 45, 75 e 100% da largura da tela.
    TINY("xs", "Muito pequena", 0.30),
    SMALL("sm", "Pequena", 0.45),
    MEDIUM("md", "Média", 0.75),
    LARGE("lg", "Grande", 1.00);

    /** "45%". */
    val percent: String get() = "${(widthFraction * 100).toInt()}%"

    /** Tocar na foto: Muito pequena → Pequena → Média → Grande → Muito pequena (o mesmo tamanho dos Ajustes). */
    fun next(): NextStreetSize = entries[(ordinal + 1) % entries.size]

    companion object {
        /** A mesma largura do padrão anterior (45%). */
        val DEFAULT = SMALL

        /** Nomes salvos pelas versões anteriores (3 tamanhos: p = 30%, m = 45%, g = 62%) → o mais perto. */
        private val LEGACY = mapOf("p" to TINY, "m" to SMALL, "g" to MEDIUM)

        fun fromId(id: String?): NextStreetSize =
            entries.firstOrNull { it.id == id } ?: id?.let { LEGACY[it] } ?: DEFAULT
    }
}

/**
 * **Foto da próxima rua** (pedido do dono, 09/12/2026): com o Waze ou o Google Maps navegando, a foto do
 * Street View da rua em que vai virar, para ver antes se ela é asfaltada ou de terra. Kotlin puro, testes em
 * `NextStreetTest`.
 *
 * **A foto sai assim que a navegação mostra a próxima rua, a qualquer distância** (pedido do dono, 09/12/2026 —
 * antes só perto da curva). Como buscar ([fetchMode]): perto da curva ([FETCH_WITHIN_M]) e andando, a esquina é
 * estimada pelo GPS — a posição andando a distância da instrução ("450 m") no rumo atual — e, com o lado
 * conhecido, a foto é de **dentro da rua nova** ([plan]); longe (a rota pode fazer curva e a estimativa erra) ou
 * parado, a rua da instrução **pelo nome**, achada pelo Geocoder perto da esquina estimada (ou de onde o
 * motorista está). Uma foto por manobra.
 *
 * **A câmera é a do Card** ([camera], pedido do dono, 09/12/2026): o enquadramento (Rua/Fachada/Mista), a
 * inclinação e o zoom escolhidos em Card → Card de corridas → Fotos da rua.
 */
object NextStreet {

    /** Até esta distância da curva a esquina é estimada pelo GPS ([plan]); mais longe, a rua vai pelo nome. */
    const val FETCH_WITHIN_M = 350

    /** Mais perto que isto a curva já está acontecendo: a estimativa pelo GPS não serve (vai pelo nome). */
    const val MIN_FETCH_M = 12

    /** Curva perto e o rumo ainda não veio (o GPS acabou de ligar): espera isto antes de ir pelo nome. */
    const val HEADING_WAIT_MS = 5_000L

    /** Quanto para dentro da rua nova fica o ponto pedido ao Street View. */
    const val INTO_STREET_M = 35.0

    /** Sem o lado: a foto é tirada este tanto antes da esquina, olhando para ela. */
    const val BEFORE_CORNER_M = 25.0

    /** GPS mais velho que isto não serve para estimar a esquina. */
    const val FIX_MAX_AGE_MS = 12_000L

    /** Navegação fora da tela por este tempo: a foto some. */
    const val HIDE_AFTER_MS = 4_000L

    /** Sem leitura de navegação por este tempo: o GPS rápido da foto desliga. */
    const val GPS_OFF_AFTER_MS = 30_000L

    /** Aviso "sem foto da rua aqui" fica este tanto na tela. */
    const val MESSAGE_MS = 5_000L

    /** Rumo pelo deslocamento entre duas posições: só a partir desta distância (GPS parado tremula). */
    const val MIN_MOVE_M = 6.0

    /** Rumo do próprio GPS só vale andando (parado, o aparelho devolve rumo aleatório). */
    const val MIN_SPEED_MS = 1.5

    /** Ponto da rua achado pelo Geocoder longe disto da esquina é de outro trecho (ou outra rua). */
    const val MAX_STREET_POINT_M = 1_500.0
    const val MIN_STREET_POINT_M = 15.0

    /** Foto mais longe que isto da esquina, para o lado da rua nova, já está dentro dela. */
    const val IN_STREET_M = 12.0
    const val IN_STREET_ANGLE = 50.0

    private const val EARTH_M = 6_371_000.0

    /** Mesma manobra = mesma rua e mesmo lado; a distância muda a cada leitura e não conta. */
    fun key(instruction: NavInstruction): String = NavInstructions.streetKey(instruction.street) + "|" + instruction.turn.name

    /** Esta manobra ganha foto? Toda rua nova, a qualquer distância; "siga em frente" não. */
    fun wantsPhoto(instruction: NavInstruction): Boolean = instruction.turn != TurnSide.STRAIGHT

    /** A esquina dá para estimar pelo GPS: posição e rumo frescos e a curva perto ([FETCH_WITHIN_M]). */
    fun precise(instruction: NavInstruction, hasFix: Boolean, hasHeading: Boolean): Boolean {
        val meters = instruction.meters ?: return false
        return hasFix && hasHeading && meters in MIN_FETCH_M..FETCH_WITHIN_M
    }

    /**
     * Como buscar a foto da manobra agora. [hasPosition] = há onde procurar a rua (GPS fresco ou a última
     * posição conhecida); [sinceSeenMs] = desde quando a manobra está na tela; [test] = teste dos Ajustes (foto
     * na hora, também "em frente").
     */
    fun fetchMode(
        instruction: NavInstruction,
        hasPosition: Boolean,
        hasFix: Boolean,
        hasHeading: Boolean,
        sinceSeenMs: Long,
        test: Boolean = false,
    ): NextFetch {
        if (!test && !wantsPhoto(instruction)) return NextFetch.NONE
        if (precise(instruction, hasFix, hasHeading)) return NextFetch.PRECISE
        if (!hasPosition) return NextFetch.WAIT
        val near = instruction.meters?.let { it <= FETCH_WITHIN_M } ?: false
        if (!test && near && hasFix && !hasHeading && sinceSeenMs < HEADING_WAIT_MS) return NextFetch.WAIT
        return NextFetch.BY_NAME
    }

    /**
     * Câmera da foto tirada em [pano] com o **enquadramento, a inclinação e o zoom do Card**: Rua = ao longo da
     * rua nova ([cameraHeading]); Fachada e Mista = virada para o ponto da rua nova (como o Card vira para o
     * endereço); inclinação só na Rua e na Mista; campo de visão pelo zoom.
     */
    fun camera(shot: StreetShot, pano: GeoPoint?, framing: StreetFraming, tiltDeg: Int, zoom: StreetZoom): NextCamera {
        val heading = when (framing) {
            StreetFraming.STREET -> cameraHeading(shot, pano)
            StreetFraming.FACADE, StreetFraming.MIXED -> {
                val target = if (shot.ahead) shot.turnPoint else shot.lookFrom
                pano?.takeIf { StreetView.metersBetween(it, target) >= MIN_MOVE_M }?.let { StreetView.bearing(it, target) }
                    ?: shot.heading
            }
        }
        return NextCamera(normalize(heading), framing.tilt(tiltDeg), zoom.fov)
    }

    /**
     * Rumo do carro: o do GPS andando; senão, o do deslocamento desde [previous] (a partir de [MIN_MOVE_M]);
     * senão null.
     */
    fun heading(previous: MoveFix?, fix: MoveFix): Double? {
        val own = fix.bearing?.takeIf { fix.speed == null || fix.speed >= MIN_SPEED_MS }
        if (own != null) return normalize(own)
        if (previous == null) return null
        if (StreetView.metersBetween(previous.point, fix.point) < MIN_MOVE_M) return null
        return StreetView.bearing(previous.point, fix.point)
    }

    /**
     * Onde fotografar. [heading] = rumo do carro; [streetPoint] = um ponto da rua nova achado pelo Geocoder
     * (usado só quando a instrução não diz o lado). null sem a distância da instrução.
     */
    fun plan(here: GeoPoint, heading: Double, instruction: NavInstruction, streetPoint: GeoPoint? = null): StreetShot? {
        val meters = instruction.meters ?: return null
        val turnPoint = destination(here, heading, meters.toDouble())
        val newHeading = instruction.turn.degrees?.let { normalize(heading + it) }
            ?: streetPoint
                ?.takeIf { StreetView.metersBetween(turnPoint, it) in MIN_STREET_POINT_M..MAX_STREET_POINT_M }
                ?.let { StreetView.bearing(turnPoint, it) }
        return if (newHeading != null) {
            StreetShot(turnPoint, destination(turnPoint, newHeading, INTO_STREET_M), newHeading, ahead = false)
        } else {
            StreetShot(turnPoint, destination(turnPoint, normalize(heading + 180.0), BEFORE_CORNER_M), normalize(heading), ahead = true)
        }
    }

    /**
     * Para onde virar a câmera da foto tirada em [pano] (ponto de onde o Google fotografou, dos metadados):
     * - foto já dentro da rua nova → olha ao longo dela ([StreetShot.heading]);
     * - foto antes da esquina (o Google não tem foto da rua nova, ou ela fica na via de onde se vem) → olha
     *   para o ponto da rua nova, isto é, para a entrada dela;
     * - sem o lado ([StreetShot.ahead]) → olha a esquina de frente.
     */
    fun cameraHeading(shot: StreetShot, pano: GeoPoint?): Double {
        if (pano == null) return shot.heading
        if (shot.ahead) {
            return if (StreetView.metersBetween(pano, shot.turnPoint) >= MIN_MOVE_M) StreetView.bearing(pano, shot.turnPoint) else shot.heading
        }
        val fromTurn = StreetView.metersBetween(shot.turnPoint, pano)
        if (fromTurn >= IN_STREET_M && angleDiff(StreetView.bearing(shot.turnPoint, pano), shot.heading) <= IN_STREET_ANGLE) {
            return shot.heading
        }
        return if (StreetView.metersBetween(pano, shot.lookFrom) >= MIN_MOVE_M) StreetView.bearing(pano, shot.lookFrom) else shot.heading
    }

    /** Ponto a [meters] de [from] no rumo [bearingDeg]. */
    fun destination(from: GeoPoint, bearingDeg: Double, meters: Double): GeoPoint {
        val d = meters / EARTH_M
        val b = Math.toRadians(bearingDeg)
        val lat1 = Math.toRadians(from.lat)
        val lon1 = Math.toRadians(from.lon)
        val lat2 = asin(sin(lat1) * cos(d) + cos(lat1) * sin(d) * cos(b))
        val lon2 = lon1 + atan2(sin(b) * sin(d) * cos(lat1), cos(d) - sin(lat1) * sin(lat2))
        return GeoPoint(Math.toDegrees(lat2), (Math.toDegrees(lon2) + 540.0) % 360.0 - 180.0)
    }

    /** Diferença entre dois rumos, 0–180°. */
    fun angleDiff(a: Double, b: Double): Double = abs(((a - b) % 360.0 + 540.0) % 360.0 - 180.0)

    fun normalize(deg: Double): Double = ((deg % 360.0) + 360.0) % 360.0
}
