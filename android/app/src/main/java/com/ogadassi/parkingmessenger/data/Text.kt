package com.ogadassi.parkingmessenger.data

/** Turns whatever the contacts app stores ("054-123 4567", "+972 54…", "00972…") into WhatsApp digits. */
object Phone {
    fun normalize(raw: String, countryCode: String = "972"): String {
        val trimmed = raw.trim()
        var digits = trimmed.filter { it.isDigit() }
        if (digits.isEmpty()) return ""
        return when {
            trimmed.startsWith("+") -> digits
            digits.startsWith("00") -> digits.drop(2)
            digits.startsWith("0") -> countryCode + digits.drop(1)
            digits.startsWith(countryCode) -> digits
            digits.length <= 10 -> countryCode + digits
            else -> digits
        }.also { digits = it }
    }

    /** "972541234567" → "054-123-4567" for Israeli numbers, "+<digits>" otherwise. */
    fun pretty(digits: String): String {
        if (digits.startsWith("972") && digits.length == 12) {
            val local = "0" + digits.drop(3)
            return "${local.substring(0, 3)}-${local.substring(3, 6)}-${local.substring(6)}"
        }
        return "+$digits"
    }
}

/** Fills the message template. Placeholders: {car} {address} {time} {date}. */
object MessageTemplate {
    const val NO_ADDRESS = "המיקום המצורף"

    fun render(template: String, car: String, address: String?, time: String, date: String): String {
        val known = address?.takeIf { it.isNotBlank() }
        // Hebrew: "ב" + "המיקום" reads "במיקום"
        val withPlace = if (known != null) template.replace("{address}", known)
        else template.replace("ב{address}", "ב" + NO_ADDRESS.removePrefix("ה")).replace("{address}", NO_ADDRESS)
        return withPlace
            .replace("{car}", car)
            .replace("{time}", time)
            .replace("{date}", date)
            .trim()
    }
}
