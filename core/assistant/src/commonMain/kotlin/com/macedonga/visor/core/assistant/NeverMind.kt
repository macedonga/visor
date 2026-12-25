package com.macedonga.visor.core.assistant

/**
 * Whether [text] says only that the wearer gives up what they were asking, in any of the languages the assistant
 * speaks. Not "cancel" or "stop": after an answer those can be about a timer or the music, which the model has to see.
 * Nor "either will do" or "nothing", which answer a question the model asked, nor "don't worry", which the wearer may be
 * dictating as the reply to a message.
 */
internal fun saysNeverMind(text: String): Boolean = plain(text.nfc()) in NEVER_MIND

private val NEVER_MIND: Set<String> by lazy {
    listOf(
        // English
        "never mind", "oh never mind", "no never mind", "actually never mind", "sorry never mind", "never mind that",
        "forget it", "forget about it",
        // Italian
        "lascia stare", "lascia perdere", "no lascia stare", "no lascia perdere", "niente lascia stare", "niente lascia perdere",
        "come non detto",
        // Spanish
        "déjalo", "nada déjalo", "no déjalo", "déjalo estar", "olvídalo",
        // French
        "laisse tomber", "laissez tomber", "non laisse tomber", "oublie", "oubliez", "oublie ça", "oubliez ça",
        // German
        "vergiss es", "vergessen Sie es", "lass gut sein",
        // Portuguese
        "deixa pra lá", "deixa para lá", "deixa", "esquece", "esqueça", "esquece isso",
        // Dutch
        "laat maar", "nee laat maar", "laat maar zitten", "vergeet het", "vergeet het maar",
        // Turkish
        "boş ver", "boş verin", "neyse", "unut gitsin", "vazgeçtim",
        // Hindi
        "रहने दो", "रहने दीजिए", "छोड़ो", "छोड़ दो", "जाने दो",
        // Japanese
        "なんでもない", "何でもない", "なんでもないです", "何でもないです", "やっぱりなんでもない", "やっぱり何でもない", "やっぱりいい",
        "やっぱりいいです", "やっぱりいいや", "やっぱいいや", "もういい", "もういいです", "もういいよ", "忘れて",
        // Korean
        "됐어", "됐어요", "아무것도 아니야", "아무것도 아니에요", "그냥 둬",
        // Chinese
        "算了", "算了吧", "当我没说", "當我沒說", "算啦",
        // Vietnamese
        "thôi", "thôi bỏ đi", "thôi khỏi", "quên đi",
        // Russian
        "неважно", "не важно", "да неважно", "ладно неважно", "забудь", "забудьте", "проехали",
        // Ukrainian
        "неважливо", "не важливо", "забудьте",
        // Polish
        "nieważne", "już nieważne", "zapomnij", "zapomnij o tym", "mniejsza o to", "mniejsza z tym",
        // Czech
        "nech to být", "nechte to být", "zapomeň na to", "zapomeňte na to",
        // Romanian
        "nu mai contează", "las-o", "las-o baltă", "lasă",
        // Hungarian
        "hagyd", "hagyjuk", "felejtsd el",
        // Greek
        "άσε", "άστο", "άστο καλύτερα", "ξέχνα το", "ξέχασέ το",
        // Swedish
        "strunta i det", "glöm det",
        // Danish
        "glem det",
        // Norwegian
        "bare glem det",
        // Finnish
        "antaa olla", "unohda", "unohda se",
        // Hebrew
        "לא משנה", "עזוב", "עזבי", "עזוב לא משנה", "עזבי לא משנה", "תשכח מזה", "תשכחי מזה", "שכח מזה",
        // Arabic
        "انس الأمر", "انسى الأمر", "انسى",
        // Indonesian
        "lupakan", "lupakan saja", "tidak jadi", "nggak jadi", "enggak jadi", "gak jadi",
        // Thai
        "ช่างมัน", "ช่างมันเถอะ", "ช่างเถอะ",
    ).mapTo(HashSet()) { plain(it.nfc()) }
}
