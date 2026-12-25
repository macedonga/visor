package com.macedonga.visor.core.assistant

/**
 * Whether [text] says only that the wearer gives up what they were asking, in any of the languages the assistant
 * speaks. Not "cancel" or "stop": after an answer those can be about a timer or the music, which the model has to see.
 * Nor "either will do", which answers a question the model asked.
 */
internal fun saysNeverMind(text: String): Boolean = plain(text.nfc()) in NEVER_MIND

private val NEVER_MIND: Set<String> by lazy {
    listOf(
        // English
        "never mind", "oh never mind", "no never mind", "actually never mind", "sorry never mind", "never mind that",
        "forget it", "forget about it", "don't worry about it",
        // Italian
        "lascia stare", "lascia perdere", "no lascia stare", "no lascia perdere", "niente lascia stare", "niente lascia perdere",
        "niente", "non importa", "non fa niente", "fa niente", "non fa nulla", "come non detto",
        // Spanish
        "no importa", "déjalo", "nada déjalo", "no déjalo", "déjalo estar", "olvídalo", "no pasa nada",
        // French
        "laisse tomber", "laissez tomber", "non laisse tomber", "oublie", "oubliez", "oublie ça", "oubliez ça",
        "ce n'est rien", "c'est pas grave", "ce n'est pas grave", "tant pis",
        // German
        "vergiss es", "vergessen Sie es", "ach egal", "schon gut", "nein schon gut", "macht nichts",
        "nicht so wichtig", "lass gut sein", "hat sich erledigt",
        // Portuguese
        "deixa pra lá", "deixa para lá", "deixa", "deixa estar", "esquece", "esqueça", "esquece isso", "não importa", "não faz mal",
        // Dutch
        "laat maar", "nee laat maar", "laat maar zitten", "vergeet het", "vergeet het maar",
        // Turkish
        "boş ver", "boş verin", "önemli değil", "neyse", "unut gitsin", "vazgeçtim",
        // Hindi
        "रहने दो", "रहने दीजिए", "कोई बात नहीं", "छोड़ो", "छोड़ दो", "जाने दो",
        // Japanese
        "なんでもない", "何でもない", "なんでもないです", "何でもないです", "やっぱりなんでもない", "やっぱり何でもない", "やっぱりいい",
        "やっぱりいいです", "やっぱりいいや", "やっぱいいや", "もういい", "もういいです", "もういいよ", "気にしないで", "忘れて",
        // Korean
        "됐어", "됐어요", "신경 쓰지 마", "신경 쓰지 마세요", "아무것도 아니야", "아무것도 아니에요", "그냥 둬",
        // Chinese
        "算了", "算了吧", "没事", "没事了", "没关系", "不用了", "当我没说", "沒事", "沒事了", "沒關係", "當我沒說", "算啦",
        // Vietnamese
        "thôi", "thôi bỏ đi", "thôi khỏi", "thôi không cần", "thôi không sao", "không cần nữa", "không có gì", "quên đi",
        // Russian
        "неважно", "не важно", "да неважно", "ладно неважно", "ничего", "забудь", "забудьте", "проехали", "не надо", "уже не надо",
        // Ukrainian
        "неважливо", "не важливо", "нічого", "байдуже", "забудьте", "не треба", "вже не треба",
        // Polish
        "nieważne", "już nieważne", "nic", "już nic", "nic takiego", "zapomnij", "zapomnij o tym", "mniejsza o to", "mniejsza z tym",
        // Czech
        "to nic", "už nic", "nevadí", "nech to být", "nechte to být", "zapomeň na to", "zapomeňte na to",
        // Romanian
        "nu contează", "nu mai contează", "las-o", "las-o baltă", "lasă", "lasă așa", "n-are importanță",
        // Hungarian
        "nem érdekes", "nem fontos", "semmi", "hagyd", "hagyjuk", "felejtsd el",
        // Greek
        "άσε", "άστο", "άστο καλύτερα", "δεν πειράζει", "τίποτα", "ξέχνα το", "ξέχασέ το",
        // Swedish
        "strunta i det", "glöm det", "det var inget", "det gör inget",
        // Danish
        "glem det", "det var ikke noget", "det gør ikke noget", "pyt med det",
        // Norwegian
        "bare glem det", "det var ikke noe", "det gjør ikke noe",
        // Finnish
        "antaa olla", "ei mitään", "unohda", "unohda se", "ei se mitään",
        // Hebrew
        "לא משנה", "עזוב", "עזבי", "עזוב לא משנה", "עזבי לא משנה", "לא חשוב", "תשכח מזה", "תשכחי מזה", "שכח מזה",
        // Arabic
        "لا يهم", "ما يهم", "مش مهم", "مو مهم", "انس الأمر", "انسى الأمر", "انسى", "لا شيء", "لا عليك", "خلاص",
        // Indonesian
        "lupakan", "lupakan saja", "tidak jadi", "nggak jadi", "enggak jadi", "gak jadi", "tidak apa-apa", "tidak usah",
        // Thai
        "ไม่เป็นไร", "ไม่เป็นไรครับ", "ไม่เป็นไรค่ะ", "ช่างมัน", "ช่างมันเถอะ", "ช่างเถอะ", "ไม่มีอะไร",
    ).mapTo(HashSet()) { plain(it.nfc()) }
}
