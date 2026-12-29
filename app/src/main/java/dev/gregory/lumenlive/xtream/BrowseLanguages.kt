package dev.gregory.lumenlive.xtream

import android.content.Context

/** Device preferences. Catalogue data is kept separate so switching languages is reversible. */
internal data class BrowseLanguages(val arabic: Boolean = false, val other: Boolean = false) {
    fun category(label: String) = when {
        isArabic(label) -> arabic
        else -> other || (!foreign(label) && LiveLabels.includesCategory(label))
    }

    fun channel(label: String, adult: Boolean) = when {
        isArabic(label) -> arabic
        else -> other || (!foreign(label) && (adult || LiveLabels.includesChannel(label)))
    }

    fun title(label: String): Boolean = when {
        isArabic(label) -> arabic
        else -> other || !foreign(label)
    }

    fun store(context: Context) = context.getSharedPreferences("browse_languages", Context.MODE_PRIVATE)
        .edit().putBoolean("arabic", arabic).putBoolean("other", other).apply()

    companion object {
        private val script = Regex("[\\u0600-\\u06ff\\u0750-\\u077f\\u0870-\\u08ff\\ufb50-\\ufdff\\ufe70-\\ufeff]")
        private val arabicTag = Regex("(?i)(?:^|[|:/_+\\[\\]( )-])(?:AR|ARA|ARAB|ARABIC|ARABIA|MBC|SHAHID|ROTANA)(?=\\s*[-|:/_+\\]()]|$)|\\b(?:ARABIC|SHAHID|ROTANA)\\b|^MBC\\s*\\d")
        // Test the provider tag, never a word inside a title (e.g. It or No).
        private val foreignTag = Regex("""(?i)^\s*[|\[]?\s*(?:(?:4K|8K|3D|FHD|UHD|HD|HDR|NF|AMZ|D\+|BE|SO|TOP)[ _|:-]+)*(?:FR|ES|DE|IT|RU|TR|PT|PL|NL|HI|IN|PK|CN|JP|KR|FA|UR|GR|SE|NO|DK|FI|RO|TH|IL|AL|IR|SC|SOC|PH|BG|KU|QC|LA|AS|IS|BN|BR|AF|HU|CZ|SK|RS|HRV|BA|VN|ID|MY|UA|HE|MX|ZA|LT|LV|EE|SI|MK|BD|BE|SO)(?=\s*[-|:/_\]])""")
        private val foreignScript = Regex("""[\p{IsCyrillic}\p{IsGreek}\p{IsHebrew}\p{IsHan}\p{IsHangul}\p{IsHiragana}\p{IsKatakana}\p{IsDevanagari}\p{IsThai}]""")
        private val foreignLabel = Regex("""(?i)^(?:(?:4K|8K|UHD|HD)\s+)?(?:FRENCH|FRANÇAIS|SPANISH|ESPAÑOL|GERMAN|DEUTSCH|HINDI|HEBREW|TURKISH|ITALIAN|RUSSIAN|POLISH|DUTCH|GREEK|PORTUGUESE|BENGALI|TAMIL|URDU|PERSIAN|FARSI|ALBANIAN|SWEDISH|KOREAN|CHINESE|JAPANESE)(?:\s+(?:MOVIES|SERIES|TV|FILMS|CHANNELS)\b|\s*[:|\-]|$)""")
        private fun foreign(label: String) = foreignTag.containsMatchIn(label) ||
            foreignScript.containsMatchIn(label) || foreignLabel.containsMatchIn(label)
        fun isArabic(label: String) = script.containsMatchIn(label) || arabicTag.containsMatchIn(label)
        fun load(context: Context): BrowseLanguages {
            val prefs = context.getSharedPreferences("browse_languages", Context.MODE_PRIVATE)
            return BrowseLanguages(prefs.getBoolean("arabic", false), prefs.getBoolean("other", false))
        }
    }
}