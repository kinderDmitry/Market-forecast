package com.marketforecast.prox

import java.util.Locale

/**
 * The scanner's "train of thought": plain statements assembled from the facts it holds about a forecast (the concrete move,
 * the odds of every target, the random-walk test, what the other horizons of the same instrument say, and what could go wrong).
 * It is a rule-based explanation of the numbers, not a separate model, and it says so when the numbers are weak.
 */
internal object ScanReasoning {
    fun explain(h: ScanHit, siblings: List<ScanHit>, ru: Boolean): List<String> {
        fun t(r: String, e: String) = if (ru) r else e
        val out = ArrayList<String>()
        val dir = if (h.signal == "LONG") 1 else -1
        val side = if (dir > 0) t("рост", "a rise") else t("снижение", "a fall")

        out.add(
            t("Что вижу: на сроке «${h.horizon.label(true)}» ожидается $side.", "What I see: on the \"${h.horizon.label(false)}\" horizon a $side is expected.") +
                if (h.setupType.isNotEmpty()) t(" Конкретное движение: ${SetupDetector.label(h.setupType, dir, true)}.", " The concrete move: ${SetupDetector.label(h.setupType, dir, false)}.")
                else t(" Явного события нет, перевес даёт сочетание индикаторов.", " There is no single event; the edge comes from the combination of indicators.")
        )

        if (siblings.isNotEmpty()) {
            val agree = siblings.count { it.signal == h.signal }
            val against = siblings.size - agree
            val list = siblings.sortedBy { it.horizon.ordinal }.joinToString(", ") { (if (it.signal == "LONG") "▲ " else "▼ ") + it.horizon.label(ru) }
            out.add(
                t("Другие сроки этого инструмента: $list. Совпадают: $agree, против: $against.", "Other horizons of this instrument: $list. Agree: $agree, against: $against.") +
                    when {
                        against == 0 && agree >= 2 -> t(" Сигнал идёт по течению: старшие сроки его поддерживают.", " The signal runs with the current: the other horizons support it.")
                        against > agree -> t(" Это идёт против большинства сроков, поэтому я осторожен.", " This runs against most horizons, so I am cautious.")
                        else -> ""
                    }
            )
        } else {
            out.add(t("Других сроков этого инструмента в списке нет: подтверждения с соседних таймфреймов у меня нет.", "There are no other horizons of this instrument on the list: no confirmation from neighbouring timeframes."))
        }

        if (h.tp1p > 0.0) {
            out.add(
                t(
                    "Шансы по истории: первая цель ${pct(h.tp1p)}, вторая ${pct(h.tp2p)}, третья ${pct(h.tp3p)}, стоп раньше цели ${pct(h.stopProb)}. Ожидание ${signed(h.ev)}R на сделку после издержек.",
                    "Odds from history: first target ${pct(h.tp1p)}, second ${pct(h.tp2p)}, third ${pct(h.tp3p)}, stop before a target ${pct(h.stopProb)}. Expectation ${signed(h.ev)}R per trade after costs."
                )
            )
        }

        if (h.edgeZ != 0.0) {
            out.add(
                when {
                    h.edgeZ >= 1.5 -> t("Проверка на случайность: z = ${one(h.edgeZ)}, план заметно лучше случайного блуждания.", "Randomness check: z = ${one(h.edgeZ)}, the plan is clearly better than a random walk.")
                    h.edgeZ >= 0.5 -> t("Проверка на случайность: z = ${one(h.edgeZ)}, преимущество слабое, возможно это шум.", "Randomness check: z = ${one(h.edgeZ)}, the edge is weak and may be noise.")
                    else -> t("Проверка на случайность: z = ${one(h.edgeZ)}, на истории план не лучше случайного блуждания.", "Randomness check: z = ${one(h.edgeZ)}, on history the plan is no better than a random walk.")
                }
            )
        }

        val grade = ReliabilityEngine.gradeOf(h.reliability)
        out.add(
            when (grade) {
                "A", "B" -> t("Надёжность $grade (${h.reliability}): доводов достаточно, чтобы рассматривать вход.", "Reliability $grade (${h.reliability}): enough arguments to consider an entry.")
                "C" -> t("Надёжность C (${h.reliability}): доводов мало, я бы ждал подтверждения.", "Reliability C (${h.reliability}): few arguments, I would wait for confirmation.")
                else -> t("Надёжность $grade (${h.reliability}): слабая идея, я бы пропустил.", "Reliability $grade (${h.reliability}): a weak idea, I would pass.")
            }
        )

        val cautions = ArrayList<String>()
        if (h.watch) cautions.add(t("после издержек выгоды нет, это только направление", "no edge after costs, it is only a direction"))
        if (h.closed) cautions.add(t("рынок закрыт, прогноз по последней сессии", "the market is closed, built on the last session"))
        if (h.tp1p in 0.001..0.29) cautions.add(t("первая цель достигается редко", "the first target is reached rarely"))
        if (h.ev < 0.05 && !h.watch) cautions.add(t("ожидание на грани нуля", "the expectation is marginal"))
        if (h.setupType.isNotEmpty() && h.edgeZ in 0.001..0.49) cautions.add(t("по таким событиям на истории преимущества не видно", "no edge is visible on past events of this kind"))
        if (cautions.isNotEmpty()) out.add(t("Что может помешать: ", "What could get in the way: ") + cautions.joinToString("; ") + ".")

        out.add(
            t(
                "Если решите входить: стоп ${fmt(h.stop)}, цели ${fmt(h.tp1)} / ${fmt(h.tp2)} / ${fmt(h.tp3)}. Рискуйте не больше 1% счёта на сделку. Это оценка по истории, а не гарантия.",
                "If you decide to enter: stop ${fmt(h.stop)}, targets ${fmt(h.tp1)} / ${fmt(h.tp2)} / ${fmt(h.tp3)}. Risk no more than 1% of the account per trade. An estimate from history, not a guarantee."
            )
        )
        return out
    }

    private fun pct(v: Double) = (v * 100).toInt().toString() + "%"
    private fun signed(v: Double) = String.format(Locale.US, "%+.2f", v)
    private fun one(v: Double) = String.format(Locale.US, "%.1f", v)
}
