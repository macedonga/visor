package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.transport.IOException

/** What the glasses say when the model cannot answer for a reason the wearer can do something about. */
private class Excuses(val key: String, val credit: String, val limit: String, val network: String, val settings: String)

/** Why [error] left the question without an answer, in [language]; null when there is nothing to do about it. */
internal fun excuse(language: String, error: Exception?): String? {
    val words = EXCUSES[language] ?: EXCUSES.getValue("en")
    return when {
        error is IOException -> words.network
        error !is ModelRefused -> null
        error.why == Refusal.KEY -> words.key
        error.why == Refusal.CREDIT -> words.credit
        error.why == Refusal.LIMIT -> words.limit
        error.why != null || error.code == 401 || error.code == 403 -> words.settings
        else -> null
    }
}

/** What the glasses say when the tools did something and the model then said nothing: all of it done and over, done with the answer lost, in doubt, or something still at it. */
private class Outcomes(val done: String, val unfinished: String, val unsure: String, val running: String)

/** What came of the tools before [error], in [language]; null when they did nothing. */
internal fun outcome(language: String, error: Exception?, did: Deeds): String? {
    val words = OUTCOMES[language] ?: OUTCOMES.getValue("en")
    return when {
        did.running -> words.running
        did.worked -> if (error is NothingSaid && !did.needsWords) words.done else words.unfinished
        did.remembered.isNotEmpty() || did.actions.any { it.ok || it.cut } -> words.unsure
        else -> null
    }
}

private val OUTCOMES = mapOf(
    "en" to Outcomes(
        "Done.",
        "Done, but I couldn't get the rest of the answer.",
        "Not everything is confirmed. Open Visor to see what was done.",
        "It is still running. Visor will show how it went.",
    ),
    "it" to Outcomes(
        "Fatto.",
        "Fatto, ma non sono riuscito ad avere il resto della risposta.",
        "Non tutto è confermato. Apri Visor per vedere cosa è stato fatto.",
        "È ancora in corso. Visor mostrerà com'è andata.",
    ),
    "es" to Outcomes(
        "Hecho.",
        "Hecho, pero no he podido obtener el resto de la respuesta.",
        "No todo está confirmado. Abre Visor para ver qué se ha hecho.",
        "Todavía está en marcha. Visor mostrará cómo ha ido.",
    ),
    "fr" to Outcomes(
        "C'est fait.",
        "C'est fait, mais je n'ai pas pu obtenir la suite de la réponse.",
        "Tout n'est pas confirmé. Ouvrez Visor pour voir ce qui a été fait.",
        "C'est toujours en cours. Visor montrera comment ça s'est passé.",
    ),
    "de" to Outcomes(
        "Erledigt.",
        "Erledigt, aber den Rest der Antwort konnte ich nicht bekommen.",
        "Nicht alles ist bestätigt. Öffne Visor, um zu sehen, was erledigt wurde.",
        "Das läuft noch. Visor zeigt, wie es ausgegangen ist.",
    ),
    "pt" to Outcomes(
        "Pronto.",
        "Pronto, mas não consegui obter o resto da resposta.",
        "Nem tudo está confirmado. Abra o Visor para ver o que foi feito.",
        "Ainda está em andamento. O Visor vai mostrar como terminou.",
    ),
    "nl" to Outcomes(
        "Gedaan.",
        "Gedaan, maar ik kon de rest van het antwoord niet krijgen.",
        "Niet alles is bevestigd. Open Visor om te zien wat er gedaan is.",
        "Het loopt nog. Visor laat zien hoe het is afgelopen.",
    ),
    "tr" to Outcomes(
        "Tamam.",
        "Tamam, ama yanıtın geri kalanını alamadım.",
        "Her şey onaylanmadı. Neyin yapıldığını görmek için Visor'ı açın.",
        "Hâlâ sürüyor. Sonucu Visor'da görebilirsiniz.",
    ),
    "hi" to Outcomes(
        "हो गया।",
        "हो गया, लेकिन मुझे बाकी जवाब नहीं मिल सका।",
        "सब कुछ पक्का नहीं हुआ है। क्या-क्या हुआ, यह देखने के लिए Visor खोलें।",
        "यह अभी चल रहा है। नतीजा Visor में दिखेगा।",
    ),
    "ja" to Outcomes(
        "完了しました。",
        "完了しましたが、回答の続きを取得できませんでした。",
        "すべてが確認できたわけではありません。Visorを開いて、実行された内容を確認してください。",
        "まだ実行中です。結果はVisorに表示されます。",
    ),
    "ko" to Outcomes(
        "완료했습니다.",
        "완료했지만 나머지 답변은 받지 못했습니다.",
        "모두 확인되지는 않았습니다. Visor를 열어 무엇이 처리되었는지 확인하세요.",
        "아직 진행 중입니다. 결과는 Visor에 표시됩니다.",
    ),
    "zh" to Outcomes(
        "好了。",
        "好了，但我没能获得其余的回答。",
        "并非全部都已确认。请打开 Visor 查看完成了哪些操作。",
        "仍在进行中。结果会显示在 Visor 中。",
    ),
    "vi" to Outcomes(
        "Xong rồi.",
        "Xong rồi, nhưng tôi không lấy được phần còn lại của câu trả lời.",
        "Chưa xác nhận được tất cả. Hãy mở Visor để xem việc nào đã xong.",
        "Việc này vẫn đang chạy. Kết quả sẽ hiện trong Visor.",
    ),
    "ru" to Outcomes(
        "Готово.",
        "Готово, но остальную часть ответа получить не удалось.",
        "Не всё подтверждено. Откройте Visor, чтобы увидеть, что сделано.",
        "Это ещё выполняется. Результат появится в Visor.",
    ),
    "uk" to Outcomes(
        "Готово.",
        "Готово, але решту відповіді отримати не вдалося.",
        "Не все підтверджено. Відкрийте Visor, щоб побачити, що зроблено.",
        "Це ще виконується. Результат з'явиться у Visor.",
    ),
    "pl" to Outcomes(
        "Gotowe.",
        "Gotowe, ale nie udało mi się uzyskać reszty odpowiedzi.",
        "Nie wszystko jest potwierdzone. Otwórz Visor, aby zobaczyć, co zostało zrobione.",
        "To jeszcze trwa. Wynik pojawi się w Visorze.",
    ),
    "cs" to Outcomes(
        "Hotovo.",
        "Hotovo, ale zbytek odpovědi se mi nepodařilo získat.",
        "Ne všechno je potvrzené. Otevřete Visor a podívejte se, co se provedlo.",
        "Ještě to běží. Výsledek se ukáže ve Visoru.",
    ),
    "ro" to Outcomes(
        "Gata.",
        "Gata, dar nu am putut obține restul răspunsului.",
        "Nu totul este confirmat. Deschide Visor ca să vezi ce s-a făcut.",
        "Încă este în curs. Rezultatul va apărea în Visor.",
    ),
    "hu" to Outcomes(
        "Kész.",
        "Kész, de a válasz többi részét nem sikerült megkapnom.",
        "Nem minden erősíthető meg. Nyisd meg a Visort, hogy lásd, mi készült el.",
        "Még folyamatban van. Az eredmény a Visorban jelenik meg.",
    ),
    "el" to Outcomes(
        "Έγινε.",
        "Έγινε, αλλά δεν μπόρεσα να λάβω την υπόλοιπη απάντηση.",
        "Δεν έχουν επιβεβαιωθεί όλα. Ανοίξτε το Visor για να δείτε τι έγινε.",
        "Εκτελείται ακόμα. Το αποτέλεσμα θα εμφανιστεί στο Visor.",
    ),
    "sv" to Outcomes(
        "Klart.",
        "Klart, men jag kunde inte få resten av svaret.",
        "Allt är inte bekräftat. Öppna Visor för att se vad som gjordes.",
        "Det pågår fortfarande. Visor visar hur det gick.",
    ),
    "da" to Outcomes(
        "Færdig.",
        "Det er gjort, men jeg kunne ikke få resten af svaret.",
        "Ikke alt er bekræftet. Åbn Visor for at se, hvad der blev gjort.",
        "Det er stadig i gang. Visor viser, hvordan det gik.",
    ),
    "nb" to Outcomes(
        "Ferdig.",
        "Det er gjort, men jeg fikk ikke resten av svaret.",
        "Ikke alt er bekreftet. Åpne Visor for å se hva som ble gjort.",
        "Det pågår fortsatt. Visor viser hvordan det gikk.",
    ),
    "fi" to Outcomes(
        "Valmis.",
        "Valmis, mutta en saanut loppua vastauksesta.",
        "Kaikkea ei ole vahvistettu. Avaa Visor nähdäksesi, mitä tehtiin.",
        "Se on vielä kesken. Visor näyttää, miten se päättyi.",
    ),
    "he" to Outcomes(
        "בוצע.",
        "בוצע, אבל לא הצלחתי לקבל את המשך התשובה.",
        "לא הכול אושר. יש לפתוח את Visor כדי לראות מה בוצע.",
        "זה עדיין מתבצע. התוצאה תופיע ב-Visor.",
    ),
    "ar" to Outcomes(
        "تم.",
        "تم ذلك، لكنني لم أتمكن من الحصول على بقية الإجابة.",
        "لم يتم تأكيد كل شيء. افتح Visor لمعرفة ما تم إنجازه.",
        "ما زال الأمر قيد التنفيذ. ستظهر النتيجة في Visor.",
    ),
    "id" to Outcomes(
        "Selesai.",
        "Selesai, tetapi saya tidak bisa mendapatkan sisa jawabannya.",
        "Belum semuanya terkonfirmasi. Buka Visor untuk melihat apa yang sudah dilakukan.",
        "Ini masih berjalan. Hasilnya akan muncul di Visor.",
    ),
    "th" to Outcomes(
        "เรียบร้อยแล้ว",
        "เรียบร้อยแล้ว แต่ฉันรับคำตอบส่วนที่เหลือไม่ได้",
        "ยังไม่ได้ยืนยันทุกอย่าง โปรดเปิด Visor เพื่อดูว่าทำอะไรไปแล้วบ้าง",
        "ยังทำงานอยู่ ผลลัพธ์จะแสดงใน Visor",
    ),
)

private val EXCUSES = mapOf(
    "en" to Excuses(
        "The AI service refused the API key. Check it in Visor.",
        "The AI account has no credit left.",
        "The AI service's limit is reached for now. Try again later.",
        "I can't reach the AI service. Check the phone's connection.",
        "The AI service refused to answer. Open Visor and check the Meta AI settings.",
    ),
    "it" to Excuses(
        "Il servizio AI ha rifiutato la chiave API. Controllala in Visor.",
        "L'account AI non ha più credito.",
        "Per ora il limite del servizio AI è raggiunto. Riprova più tardi.",
        "Non riesco a raggiungere il servizio AI. Controlla la connessione del telefono.",
        "Il servizio AI si è rifiutato di rispondere. Apri Visor e controlla le impostazioni di Meta AI.",
    ),
    "es" to Excuses(
        "El servicio de IA rechazó la clave de API. Revísala en Visor.",
        "La cuenta de IA no tiene saldo.",
        "Por ahora se ha alcanzado el límite del servicio de IA. Inténtalo más tarde.",
        "No puedo conectar con el servicio de IA. Revisa la conexión del teléfono.",
        "El servicio de IA se negó a responder. Abre Visor y revisa los ajustes de Meta AI.",
    ),
    "fr" to Excuses(
        "Le service d'IA a refusé la clé API. Vérifiez-la dans Visor.",
        "Le compte d'IA n'a plus de crédit.",
        "La limite du service d'IA est atteinte pour l'instant. Réessayez plus tard.",
        "Je n'arrive pas à joindre le service d'IA. Vérifiez la connexion du téléphone.",
        "Le service d'IA a refusé de répondre. Ouvrez Visor et vérifiez les réglages de Meta AI.",
    ),
    "de" to Excuses(
        "Der KI-Dienst hat den API-Schlüssel abgelehnt. Prüfe ihn in Visor.",
        "Das KI-Konto hat kein Guthaben mehr.",
        "Das Limit des KI-Dienstes ist vorerst erreicht. Versuche es später noch einmal.",
        "Ich kann den KI-Dienst nicht erreichen. Prüfe die Verbindung des Telefons.",
        "Der KI-Dienst hat die Antwort verweigert. Öffne Visor und prüfe die Einstellungen für Meta AI.",
    ),
    "pt" to Excuses(
        "O serviço de IA recusou a chave de API. Verifique-a no Visor.",
        "A conta de IA não tem mais crédito.",
        "O limite do serviço de IA foi atingido por enquanto. Tente de novo mais tarde.",
        "Não consigo acessar o serviço de IA. Verifique a conexão do telefone.",
        "O serviço de IA se recusou a responder. Abra o Visor e verifique as configurações do Meta AI.",
    ),
    "nl" to Excuses(
        "De AI-dienst heeft de API-sleutel geweigerd. Controleer hem in Visor.",
        "Het AI-account heeft geen tegoed meer.",
        "De limiet van de AI-dienst is voorlopig bereikt. Probeer het later opnieuw.",
        "Ik kan de AI-dienst niet bereiken. Controleer de verbinding van de telefoon.",
        "De AI-dienst weigerde te antwoorden. Open Visor en controleer de instellingen van Meta AI.",
    ),
    "tr" to Excuses(
        "Yapay zekâ hizmeti API anahtarını reddetti. Visor'da kontrol edin.",
        "Yapay zekâ hesabında bakiye kalmadı.",
        "Yapay zekâ hizmetinin sınırına şimdilik ulaşıldı. Daha sonra tekrar deneyin.",
        "Yapay zekâ hizmetine ulaşamıyorum. Telefonun bağlantısını kontrol edin.",
        "Yapay zekâ hizmeti yanıt vermeyi reddetti. Visor'ı açın ve Meta AI ayarlarını kontrol edin.",
    ),
    "hi" to Excuses(
        "AI सेवा ने API कुंजी अस्वीकार कर दी। उसे Visor में जाँचें।",
        "AI खाते में क्रेडिट नहीं बचा है।",
        "AI सेवा की सीमा अभी पूरी हो चुकी है। बाद में फिर कोशिश करें।",
        "मैं AI सेवा तक नहीं पहुँच पा रहा हूँ। फ़ोन का कनेक्शन जाँचें।",
        "AI सेवा ने जवाब देने से मना कर दिया। Visor खोलें और Meta AI की सेटिंग जाँचें।",
    ),
    "ja" to Excuses(
        "AIサービスにAPIキーが拒否されました。Visorで確認してください。",
        "AIアカウントのクレジット残高がありません。",
        "AIサービスの利用上限に達しました。しばらくしてからもう一度お試しください。",
        "AIサービスに接続できません。スマートフォンの接続を確認してください。",
        "AIサービスが回答を拒否しました。Visorを開いて、Meta AIの設定を確認してください。",
    ),
    "ko" to Excuses(
        "AI 서비스가 API 키를 거부했습니다. Visor에서 확인하세요.",
        "AI 계정에 남은 크레딧이 없습니다.",
        "AI 서비스의 사용 한도에 도달했습니다. 나중에 다시 시도하세요.",
        "AI 서비스에 연결할 수 없습니다. 휴대전화의 연결을 확인하세요.",
        "AI 서비스가 답변을 거부했습니다. Visor를 열고 Meta AI 설정을 확인하세요.",
    ),
    "zh" to Excuses(
        "AI 服务拒绝了 API 密钥。请在 Visor 中检查。",
        "AI 账户的余额已用完。",
        "AI 服务暂时达到了使用上限。请稍后再试。",
        "我无法连接到 AI 服务。请检查手机的网络连接。",
        "AI 服务拒绝回答。请打开 Visor 并检查 Meta AI 设置。",
    ),
    "vi" to Excuses(
        "Dịch vụ AI đã từ chối khóa API. Hãy kiểm tra lại trong Visor.",
        "Tài khoản AI đã hết số dư.",
        "Dịch vụ AI tạm thời đã đạt giới hạn sử dụng. Hãy thử lại sau.",
        "Tôi không kết nối được với dịch vụ AI. Hãy kiểm tra kết nối của điện thoại.",
        "Dịch vụ AI đã từ chối trả lời. Hãy mở Visor và kiểm tra cài đặt Meta AI.",
    ),
    "ru" to Excuses(
        "Сервис ИИ отклонил ключ API. Проверьте его в Visor.",
        "На счёте сервиса ИИ закончились средства.",
        "Лимит сервиса ИИ пока исчерпан. Попробуйте позже.",
        "Не удаётся связаться с сервисом ИИ. Проверьте подключение телефона.",
        "Сервис ИИ отказался отвечать. Откройте Visor и проверьте настройки Meta AI.",
    ),
    "uk" to Excuses(
        "Сервіс ШІ відхилив ключ API. Перевірте його у Visor.",
        "На рахунку сервісу ШІ закінчилися кошти.",
        "Ліміт сервісу ШІ наразі вичерпано. Спробуйте пізніше.",
        "Не вдається зв'язатися із сервісом ШІ. Перевірте з'єднання телефона.",
        "Сервіс ШІ відмовився відповідати. Відкрийте Visor і перевірте налаштування Meta AI.",
    ),
    "pl" to Excuses(
        "Usługa AI odrzuciła klucz API. Sprawdź go w Visor.",
        "Na koncie AI skończyły się środki.",
        "Limit usługi AI został na razie wyczerpany. Spróbuj później.",
        "Nie mogę połączyć się z usługą AI. Sprawdź połączenie telefonu.",
        "Usługa AI odmówiła odpowiedzi. Otwórz Visor i sprawdź ustawienia Meta AI.",
    ),
    "cs" to Excuses(
        "Služba AI odmítla klíč API. Zkontrolujte ho ve Visoru.",
        "Na účtu AI už není žádný kredit.",
        "Limit služby AI je prozatím vyčerpaný. Zkuste to později.",
        "Nemůžu se spojit se službou AI. Zkontrolujte připojení telefonu.",
        "Služba AI odmítla odpovědět. Otevřete Visor a zkontrolujte nastavení Meta AI.",
    ),
    "ro" to Excuses(
        "Serviciul AI a refuzat cheia API. Verific-o în Visor.",
        "Contul AI nu mai are credit.",
        "Limita serviciului AI a fost atinsă deocamdată. Încearcă din nou mai târziu.",
        "Nu pot ajunge la serviciul AI. Verifică conexiunea telefonului.",
        "Serviciul AI a refuzat să răspundă. Deschide Visor și verifică setările Meta AI.",
    ),
    "hu" to Excuses(
        "Az AI-szolgáltatás elutasította az API-kulcsot. Ellenőrizd a Visorban.",
        "Elfogyott az AI-fiók egyenlege.",
        "Az AI-szolgáltatás kerete egyelőre betelt. Próbáld újra később.",
        "Nem érem el az AI-szolgáltatást. Ellenőrizd a telefon kapcsolatát.",
        "Az AI-szolgáltatás nem volt hajlandó válaszolni. Nyisd meg a Visort, és ellenőrizd a Meta AI beállításait.",
    ),
    "el" to Excuses(
        "Η υπηρεσία AI απέρριψε το κλειδί API. Ελέγξτε το στο Visor.",
        "Ο λογαριασμός AI δεν έχει άλλο υπόλοιπο.",
        "Το όριο της υπηρεσίας AI έχει εξαντληθεί προς το παρόν. Δοκιμάστε ξανά αργότερα.",
        "Δεν μπορώ να συνδεθώ με την υπηρεσία AI. Ελέγξτε τη σύνδεση του τηλεφώνου.",
        "Η υπηρεσία AI αρνήθηκε να απαντήσει. Ανοίξτε το Visor και ελέγξτε τις ρυθμίσεις του Meta AI.",
    ),
    "sv" to Excuses(
        "AI-tjänsten avvisade API-nyckeln. Kontrollera den i Visor.",
        "AI-kontot har inget saldo kvar.",
        "AI-tjänstens gräns är nådd för tillfället. Försök igen senare.",
        "Jag når inte AI-tjänsten. Kontrollera telefonens anslutning.",
        "AI-tjänsten vägrade att svara. Öppna Visor och kontrollera inställningarna för Meta AI.",
    ),
    "da" to Excuses(
        "AI-tjenesten afviste API-nøglen. Tjek den i Visor.",
        "AI-kontoen har ikke mere kredit.",
        "AI-tjenestens grænse er nået for nu. Prøv igen senere.",
        "Jeg kan ikke få forbindelse til AI-tjenesten. Tjek telefonens forbindelse.",
        "AI-tjenesten nægtede at svare. Åbn Visor, og tjek indstillingerne for Meta AI.",
    ),
    "nb" to Excuses(
        "AI-tjenesten avviste API-nøkkelen. Sjekk den i Visor.",
        "AI-kontoen har ikke mer kreditt.",
        "Grensen for AI-tjenesten er nådd for nå. Prøv igjen senere.",
        "Jeg får ikke kontakt med AI-tjenesten. Sjekk telefonens tilkobling.",
        "AI-tjenesten nektet å svare. Åpne Visor og sjekk innstillingene for Meta AI.",
    ),
    "fi" to Excuses(
        "Tekoälypalvelu hylkäsi API-avaimen. Tarkista se Visorissa.",
        "Tekoälytilillä ei ole enää saldoa.",
        "Tekoälypalvelun raja on toistaiseksi täynnä. Yritä myöhemmin uudelleen.",
        "En saa yhteyttä tekoälypalveluun. Tarkista puhelimen yhteys.",
        "Tekoälypalvelu kieltäytyi vastaamasta. Avaa Visor ja tarkista Meta AI:n asetukset.",
    ),
    "he" to Excuses(
        "שירות ה-AI דחה את מפתח ה-API. יש לבדוק אותו ב-Visor.",
        "לא נותרה יתרה בחשבון ה-AI.",
        "שירות ה-AI הגיע למגבלה בינתיים. אפשר לנסות שוב מאוחר יותר.",
        "אין לי גישה לשירות ה-AI. יש לבדוק את החיבור של הטלפון.",
        "שירות ה-AI סירב לענות. יש לפתוח את Visor ולבדוק את הגדרות Meta AI.",
    ),
    "ar" to Excuses(
        "رفضت خدمة الذكاء الاصطناعي مفتاح API. تحقق منه في Visor.",
        "نفد رصيد حساب الذكاء الاصطناعي.",
        "تم بلوغ حد خدمة الذكاء الاصطناعي حاليًا. حاول مرة أخرى لاحقًا.",
        "لا يمكنني الوصول إلى خدمة الذكاء الاصطناعي. تحقق من اتصال الهاتف.",
        "رفضت خدمة الذكاء الاصطناعي الإجابة. افتح Visor وتحقق من إعدادات Meta AI.",
    ),
    "id" to Excuses(
        "Layanan AI menolak kunci API. Periksa di Visor.",
        "Kredit akun AI sudah habis.",
        "Batas layanan AI sudah tercapai untuk saat ini. Coba lagi nanti.",
        "Saya tidak bisa menghubungi layanan AI. Periksa koneksi ponsel.",
        "Layanan AI menolak menjawab. Buka Visor dan periksa pengaturan Meta AI.",
    ),
    "th" to Excuses(
        "บริการ AI ปฏิเสธคีย์ API โปรดตรวจสอบใน Visor",
        "บัญชี AI ไม่มีเครดิตเหลือแล้ว",
        "บริการ AI ถึงขีดจำกัดการใช้งานแล้วในตอนนี้ โปรดลองอีกครั้งภายหลัง",
        "ฉันติดต่อบริการ AI ไม่ได้ โปรดตรวจสอบการเชื่อมต่อของโทรศัพท์",
        "บริการ AI ปฏิเสธที่จะตอบ โปรดเปิด Visor แล้วตรวจสอบการตั้งค่า Meta AI",
    ),
)
