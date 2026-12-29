package dev.gregory.lumenlive.ui

import java.util.Locale

// The portal mixes languages, even between two copies of the same title.
private val genreNames = buildMap {
    for (row in listOf(
        "Action|Acción|Azione|Ação|אקשן|حركة", "Adventure|Aventura|Aventure|Abenteuer|הרפתקאות",
        "Animation|Animación|Animatie|אנימציה|رسوم متحركة", "Biography", "Comedy|Comédia|Comedia|Comédie|Commedia|Comdy|Komedie|Komödie|קומדיה|Комедия",
        "Crime|Crimen|Bűnügyi|פשע|Криминален", "Documentary|Documental|Documentaire|Dokumentarfilm|Dokumentum|דוקומנטרי",
        "Drama|Drame|Dramma|Dráma|דרמה|دراما|Драма", "Education", "Family|Familial|Familia|Familie|משפחה",
        "Fantasy|Fantastique|Fantasía", "History|Historia|História|Storia|Historical|הסטוריה|تاريخ",
        "Horror|Terror", "Kids|ילדים", "Music|Música|מוסיקה", "Musical", "Mystery|Mystère|Mistério|Misterio|Rejtély|מסתורין",
        "Reality", "Religion|Religious", "Romance|Romantic|רומנטי", "Science Fiction|Sci-Fi|Ciencia ficción|מדע בדיוני|Fantascienza",
        "Soap", "Sports|Sport", "Supernatural", "Talk|דיבורים", "Thriller|Suspense|إثارة", "TV Movie|Película de TV|Téléfilm",
        "War|Bélica|Guerra|מלחמה", "Western", "Politics", "Entertainment", "Podcast", "Digital",
    )) {
        val words = row.split('|')
        for (word in words) put(word.lowercase(Locale.ROOT), listOf(words.first()))
    }
    for (word in listOf("Action & Adventure", "אקשן והרפתקאות", "حركة ومغامرة", "Екшън и приключение"))
        put(word.lowercase(Locale.ROOT), listOf("Action", "Adventure"))
    for (word in listOf("Sci-Fi & Fantasy", "מדע בדיוני ופנטזיה", "Science-Fiction & Fantastique", "خيال علمي وفانتازيا"))
        put(word.lowercase(Locale.ROOT), listOf("Science Fiction", "Fantasy"))
    put("war & politics", listOf("War", "Politics"))
    put("animation.comedy", listOf("Animation", "Comedy"))
}

internal fun filterGenres(label: String): List<String> = genreNames[label.trim().lowercase(Locale.ROOT)].orEmpty()
