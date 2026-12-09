package br.com.mapp.core

import br.com.mapp.core.geo.PhotoKind
import br.com.mapp.core.geo.PhotoMilestone
import br.com.mapp.core.geo.PhotoMilestones
import br.com.mapp.core.geo.StreetViewBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Aviso a cada 1.000 imagens do Google no mês (pedido do dono, 09/12/2026). */
class PhotoMilestoneTest {

    private val month = "2026-12"

    @Test
    fun everyThousandOfTheMonth() {
        val before = StreetViewBudget(month, 999)
        val hit = PhotoMilestones.crossed(PhotoKind.STREET, month, before, before.spend(month))
        assertEquals(PhotoMilestone(PhotoKind.STREET, 1_000, month), hit)
        assertNull(PhotoMilestones.crossed(PhotoKind.STREET, month, StreetViewBudget(month, 1_000), StreetViewBudget(month, 1_001)))
        assertNull(PhotoMilestones.crossed(PhotoKind.STREET, month, StreetViewBudget(month, 998), StreetViewBudget(month, 999)))
        assertEquals(2_000, PhotoMilestones.crossed(PhotoKind.SATELLITE, month, StreetViewBudget(month, 1_999), StreetViewBudget(month, 2_000))?.count)
        // Mês virou: o contador recomeça e a 1ª imagem não é marco.
        assertNull(PhotoMilestones.crossed(PhotoKind.STREET, month, StreetViewBudget("2026-11", 4_999), StreetViewBudget(month, 1)))
    }

    @Test
    fun textInPortuguese() {
        val m = PhotoMilestone(PhotoKind.STREET, 1_000, month)
        assertEquals("📷 1.000 fotos da rua no mês", m.title)
        assertEquals(
            "O MApp já pegou 1.000 fotos da rua do Google (Card, notificação, Atividades e foto da próxima rua) em " +
                "dezembro. O Google não cobra as 10.000 primeiras do mês; o MApp para em 9.500 — faltam 8.500.",
            m.message,
        )
        assertEquals("🛰️ 3.000 vistas de satélite no mês", PhotoMilestone(PhotoKind.SATELLITE, 3_000, month).title)
        assertEquals("este mês", PhotoMilestones.monthName("x"))
    }

    @Test
    fun queueKeepsEachMilestoneOnce() {
        val a = PhotoMilestone(PhotoKind.STREET, 1_000, month)
        val b = PhotoMilestone(PhotoKind.SATELLITE, 1_000, month)
        val queue = PhotoMilestones.enqueue(PhotoMilestones.enqueue(listOf(a), a), b)
        assertEquals(listOf(a, b), queue)
        assertEquals(queue, PhotoMilestones.decode(PhotoMilestones.encode(queue)))
        assertEquals(emptyList<PhotoMilestone>(), PhotoMilestones.decode(null))
        assertEquals(listOf(a), PhotoMilestones.decode("lixo\n${a.encode()}\nrua|0|$month"))
    }
}
