package dev.gregory.lumenlive.metadata

import java.text.Normalizer
import java.util.Locale

// Shared contract with the exporter: retain the exact display label, including any year.
internal fun publicTitleKey(name: String): String {
    val normalized = Normalizer.normalize(name, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    return buildString(normalized.length) {
        var space = false
        for (char in normalized) {
            // Java also calls the four ASCII information separators whitespace, but Unicode doesn't.
            if ((char.isWhitespace() && char !in '\u001c'..'\u001f') || char == '\u0085') {
                space = isNotEmpty()
            } else {
                if (space) append(' ')
                append(char)
                space = false
            }
        }
    }
}
