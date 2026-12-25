package br.com.mapp.core.goal

import java.time.LocalDate

/**
 * Rotina do motorista (pedido do dono, 06/12/2026): só Uber, ou Uber + outro emprego (CLT) com folgas
 * que não caem em dias fixos — o motorista marca cada folga no calendário do 🚩 Metas. Na folga ele
 * costuma rodar bem mais (10 a 12 h em vez de 6 h), ou pode descansar: o MApp separa o **dia comum** do
 * **dia de folga**, cada um com a sua média, e divide as metas pelo peso de cada dia.
 * [askOffDay] = perguntar "Hoje foi folga do outro emprego?" quando rodar muito mais que num dia comum.
 */
data class Routine(
    val otherJob: Boolean = false,
    val offDays: Set<LocalDate> = emptySet(),
    val askOffDay: Boolean = true,
) {
    /** [date] é folga marcada (só vale com outro emprego). */
    fun isOff(date: LocalDate): Boolean = otherJob && date in offDays

    /** Marca ou desmarca a folga de [date]. */
    fun toggle(date: LocalDate): Routine = copy(offDays = if (date in offDays) offDays - date else offDays + date)

    fun withOff(date: LocalDate, off: Boolean): Routine = copy(offDays = if (off) offDays + date else offDays - date)

    /** "v1|1|1|2026-12-05,2026-12-06". */
    fun encode(): String =
        "v1|${if (otherJob) 1 else 0}|${if (askOffDay) 1 else 0}|" + offDays.sorted().joinToString(",")

    companion object {
        /** Folgas guardadas: as dos últimos 3 anos (o calendário dos Relatórios mostra as antigas) e as que vêm. */
        const val KEEP_DAYS = 1096L

        /** Lê o que [encode] gravou; texto estragado = rotina vazia (só Uber). */
        fun decode(text: String?): Routine {
            val p = text?.split('|') ?: return Routine()
            if (p.size != 4 || p[0] != "v1") return Routine()
            val days = p[3].split(',').mapNotNull { runCatching { LocalDate.parse(it.trim()) }.getOrNull() }.toSet()
            return Routine(otherJob = p[1] == "1", offDays = days, askOffDay = p[2] == "1")
        }
    }

    /** Tira as folgas mais velhas que [KEEP_DAYS] antes de [today] (3 anos). */
    fun pruned(today: LocalDate): Routine = copy(offDays = offDays.filter { it >= today.minusDays(KEEP_DAYS) }.toSet())
}

/**
 * O que o MApp aprendeu da rotina nos últimos 30 dias: o **dia comum** e o **dia de folga** em que rodou,
 * cada um com a sua média sem os dias fora da curva ([TypicalDays.of]); [offWorkRate] = chance de rodar
 * numa folga marcada (folga sem rodar é descanso: não entra em média nenhuma); [offFactor] = quantas
 * vezes uma folga rende um dia comum (peso dela na divisão da meta; 1 sem dados).
 */
data class RoutineProfile(
    val common: TypicalDay?,
    val off: TypicalDay?,
    val offWorkRate: Double,
    val offFactor: Double,
    /** Costume de rodar em cada dia da semana (só dias comuns, sem as folgas marcadas). */
    val habit: WorkHabit = WorkHabit.EVERY_DAY,
) {
    companion object {
        val EMPTY = RoutineProfile(null, null, 1.0, 1.0)
    }
}

/**
 * Previsão com a rotina: [isOff] = folga marcada, [off] = o dia de folga normal, [offChance] = chance de
 * rodar numa folga. Os dias comuns seguem o costume (`WorkHabit`) e o dia normal comum.
 */
data class RoutineOutlook(
    val isOff: (LocalDate) -> Boolean,
    val off: TypicalDay?,
    val offChance: Double,
)

object Routines {
    /** Folgas rodadas que bastam para a média do dia de folga. */
    const val MIN_OFF_DAYS = 2
    /** Teto do peso da folga (uma folga vale no máximo 4 dias comuns). */
    const val MAX_FACTOR = 4.0
    /** Pergunta "Hoje foi folga?" a partir destas horas rodando… */
    const val ASK_HOURS = 9.0
    /** …e de tantas vezes as horas do dia comum (quando já se sabe). */
    const val ASK_RATIO = 1.5

    /**
     * Dia comum × dia de folga pelos dias rodados [days] (`TypicalDays.days`, últimos 30 dias) e pelas
     * folgas marcadas. [worked] = dias rodados (`WorkDays.of`), para a chance de rodar numa folga.
     */
    fun profile(days: List<WorkedDay>, routine: Routine, today: LocalDate, worked: Set<LocalDate>): RoutineProfile {
        val habit = WorkDays.habit(worked, today, routine::isOff)
        if (!routine.otherJob) return RoutineProfile(TypicalDays.of(days), null, 1.0, 1.0, habit)
        val common = TypicalDays.of(days.filter { !routine.isOff(it.date) })
        val off = TypicalDays.of(days.filter { routine.isOff(it.date) }, MIN_OFF_DAYS)
        val pastOff = routine.offDays.filter { it < today && it >= today.minusDays(TypicalDays.WINDOW_DAYS) }
        val rate = if (pastOff.size >= MIN_OFF_DAYS) pastOff.count { it in worked }.toDouble() / pastOff.size else 1.0
        val factor = if (common != null && off != null && common.gross > 0) {
            (off.gross / common.gross).coerceIn(1.0, MAX_FACTOR)
        } else {
            1.0
        }
        return RoutineProfile(common, off, rate, factor, habit)
    }

    /** Peso de cada dia na divisão da meta: folga marcada = [RoutineProfile.offFactor], dia comum = 1. */
    fun factor(routine: Routine, profile: RoutineProfile): (LocalDate) -> Double =
        if (!routine.otherJob || profile.offFactor <= 1.0) GoalPlan.NO_FACTOR
        else { d -> if (routine.isOff(d)) profile.offFactor else 1.0 }

    /**
     * Chance de rodar em cada dia, para dividir a meta mensal só pelos dias que costuma rodar: folga
     * marcada = [RoutineProfile.offWorkRate]; dia comum = o costume do dia da semana ([RoutineProfile.habit];
     * pouco histórico = todo dia).
     */
    fun chance(routine: Routine, profile: RoutineProfile): (LocalDate) -> Double =
        { d -> if (routine.isOff(d)) profile.offWorkRate else profile.habit.chance(d) }

    /**
     * Perguntar agora "Hoje foi folga do outro emprego?": outro emprego, pergunta ligada, [day] não
     * marcado, ainda não perguntado nesse dia ([askedDay]) e rodando há [hours] ≥ [ASK_HOURS] — e, sabendo
     * as horas do dia comum ([commonHours]), pelo menos [ASK_RATIO] vezes elas.
     */
    fun shouldAsk(routine: Routine, day: LocalDate, hours: Double, commonHours: Double?, askedDay: LocalDate?): Boolean {
        if (!routine.otherJob || !routine.askOffDay || routine.isOff(day) || askedDay == day) return false
        if (hours < ASK_HOURS) return false
        return commonHours == null || commonHours <= 0 || hours >= commonHours * ASK_RATIO
    }
}
