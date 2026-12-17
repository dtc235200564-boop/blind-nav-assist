package com.blindnav.assist.onboarding

import java.util.Locale

/**
 * Bộ phân tích câu nói / chuỗi nhập chiều cao tiếng Việt sang đơn vị cm (TV3 - Ngày 5 / Thứ 6).
 *
 * Hỗ trợ các cách nói tự nhiên của người khiếm thị khi nhập chiều cao bằng giọng nói:
 * - Số trực tiếp theo cm: `"170"`, `"170 cm"`, `"cao 165 xăng ti mét"`
 * - Dạng mét + cm: `"1 mét 70"`, `"1m68"`, `"1 m 65"`, `"1.69"`, `"1,72 m"`
 * - Số đọc bằng chữ tiếng Việt cơ bản: `"một mét bảy mươi"`, `"một mét sáu lăm"`, `"một trăm bảy mươi"`
 */
object VoiceHeightParser {

    private val METER_CM_REGEX = Regex("""(\d)\s*(?:m|mét|met|[.,])\s*(\d{1,2})""")
    private val PURE_CM_REGEX = Regex("""\b(1\d{2}|2[0-2]\d)\b""")

    /** Trả về chiều cao (cm) hợp lệ trong `[100, 230]`, hoặc `null` nếu không nhận diện được. */
    fun parseHeightCm(rawText: String): Double? {
        val cleaned = rawText.trim().lowercase(Locale.ROOT)
        if (cleaned.isEmpty()) return null

        // 1. Khớp dạng "1m70", "1 mét 68", "1.7", "1,65 m"
        METER_CM_REGEX.find(cleaned)?.let { match ->
            val meters = match.groupValues[1].toIntOrNull() ?: return@let
            val fracStr = match.groupValues[2]
            val cmPart = if (fracStr.length == 1) fracStr.toInt() * 10 else fracStr.toInt()
            val totalCm = meters * 100.0 + cmPart
            if (totalCm in UserProfileMath.MIN_HEIGHT_CM..UserProfileMath.MAX_HEIGHT_CM) {
                return totalCm
            }
        }

        // 2. Khớp dạng số nguyên cm trực tiếp: "170", "cao 168 cm"
        PURE_CM_REGEX.find(cleaned)?.let { match ->
            val totalCm = match.groupValues[1].toDoubleOrNull()
            if (totalCm != null && totalCm in UserProfileMath.MIN_HEIGHT_CM..UserProfileMath.MAX_HEIGHT_CM) {
                return totalCm
            }
        }

        // 3. Khớp dạng đọc chữ tiếng Việt: "một mét bảy mươi", "một mét sáu lăm", "một trăm sáu tám"
        return parseVietnameseWords(cleaned)
    }

    private fun parseVietnameseWords(text: String): Double? {
        val normalized = text
            .replace("mét", "m")
            .replace("met", "m")
            .replace("trăm", "m")
            .replace("tram", "m")
            .replace("linh", "")
            .replace("lẻ", "")
            .replace("le", "")

        val tokens = normalized.split(Regex("""\s+""")).filter { it.isNotBlank() }
        val mIndex = tokens.indexOfFirst { it == "m" }
        if (mIndex <= 0 || mIndex >= tokens.lastIndex) return null

        val meters = wordToDigit(tokens[mIndex - 1]) ?: return null
        if (meters !in 1..2) return null

        val tail = tokens.subList(mIndex + 1, tokens.size)
        val cmPart = parseTwoDigitTail(tail) ?: return null
        val total = meters * 100.0 + cmPart
        return if (total in UserProfileMath.MIN_HEIGHT_CM..UserProfileMath.MAX_HEIGHT_CM) total else null
    }

    private fun parseTwoDigitTail(tail: List<String>): Int? {
        val digits = mutableListOf<Int>()
        var hasMuoi = false
        for (tok in tail) {
            if (tok == "mươi" || tok == "muoi" || tok == "mười") {
                hasMuoi = true
                if (digits.isEmpty() && tok == "mười") digits.add(1)
                continue
            }
            val d = wordToDigit(tok)
            if (d != null) {
                digits.add(d)
                if (digits.size == 2) break
            }
        }
        return when (digits.size) {
            1 -> if (hasMuoi || digits[0] in 1..9) digits[0] * 10 else null
            2 -> digits[0] * 10 + digits[1]
            else -> null
        }
    }

    private fun wordToDigit(word: String): Int? = when (word) {
        "không", "khong", "0" -> 0
        "một", "mot", "mốt", "1" -> 1
        "hai", "2" -> 2
        "ba", "3" -> 3
        "bốn", "bon", "tư", "tu", "4" -> 4
        "năm", "nam", "lăm", "lam", "nhăm", "5" -> 5
        "sáu", "sau", "6" -> 6
        "bảy", "bay", "bẩy", "7" -> 7
        "tám", "tam", "8" -> 8
        "chín", "chin", "9" -> 9
        else -> null
    }
}
