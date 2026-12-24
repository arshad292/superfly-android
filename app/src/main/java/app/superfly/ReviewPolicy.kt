package app.superfly

import okhttp3.HttpUrl

/**
 * Decides which actions need the user's approval. It runs in the app, so on-screen text that
 * talks the model into something can't skip it: the model may ask for more reviews, never fewer.
 */
object ReviewPolicy {
    private val riskyWords = wordList(
        // English, which is also what developers name their buttons in
        "send post publish tweet submit delete remove erase trash reset wipe install uninstall pay buy purchase order",
        "checkout donate transfer withdraw deposit subscribe unsubscribe book bid confirm approve authorize accept",
        "agree allow grant call block deactivate logout signout",
        // Spanish and Portuguese
        "enviar publicar eliminar borrar excluir apagar pagar comprar confirmar instalar desinstalar transferir",
        "reservar llamar permitir aceptar aceitar restablecer redefinir suscribirse assinar donar doar",
        // French and Italian
        "envoyer publier supprimer effacer payer acheter confirmer installer désinstaller transférer commander réserver",
        "appeler autoriser accepter réinitialiser invia pubblica elimina cancella paga acquista conferma installa",
        "disinstalla trasferisci ordina prenota chiama consenti accetta ripristina abbonati",
        // German and Turkish
        "senden abschicken posten veröffentlichen löschen entfernen zahlen bezahlen kaufen bestätigen installieren",
        "deinstallieren überweisen bestellen buchen anrufen zulassen erlauben akzeptieren zurücksetzen abonnieren",
        "abmelden gönder paylaş sil kaldır öde onayla yükle kabul",
        // Indonesian and Russian
        "kirim hapus bayar beli konfirmasi instal izinkan terima отправить опубликовать удалить оплатить купить",
        "подтвердить установить перевести заказать позвонить разрешить принять сбросить выйти",
        // Arabic, Hindi and Malayalam
        "إرسال أرسل نشر حذف مسح دفع ادفع شراء تأكيد تثبيت تحويل طلب حجز اتصال سماح السماح قبول اشتراك",
        "भेजें हटाएं हटाएँ मिटाएं मिटाएँ भुगतान खरीदें ख़रीदें पुष्टि इंस्टॉल अनइंस्टॉल ट्रांसफ़र अनुमति स्वीकार रीसेट",
        "അയയ്ക്കുക അയയ്‌ക്കുക അയക്കുക ഇല്ലാതാക്കുക വാങ്ങുക സ്ഥിരീകരിക്കുക ഇൻസ്റ്റാൾ അനുവദിക്കുക വിളിക്കുക",
    )
    private val riskyPhrases = listOf(
        "sign out", "log out", "check out", "clear all", "clear data", "clear storage", "clear history",
        "cerrar sesión", "terminar sessão", "se déconnecter", "satın al", "izin ver", "pesan sekarang", "تسجيل الخروج", "साइन आउट", "पोस्ट करें", "ऑर्डर करें", "कॉल करें",
        // Chinese, Japanese and Korean don't put spaces between words.
        "发送", "發送", "发布", "删除", "刪除", "支付", "付款", "购买", "購買", "确认", "安装", "卸载", "转账", "下单", "允许", "重置",
        "確認", "安裝", "轉帳", "允許",
        "送信", "投稿", "削除", "支払", "購入", "インストール", "振込", "注文", "予約", "許可", "同意", "リセット", "ログアウト",
        "보내기", "전송", "게시", "삭제", "결제", "구매", "설치", "송금", "주문", "예약", "허용", "동의", "초기화", "로그아웃",
    )

    /** Screens where every tap grants a permission or changes what's installed. */
    private val riskyPackages = listOf("packageinstaller", "permissioncontroller")

    private val searchWords = wordList("search find url query omnibox")

    /** Pages on well-known sites that only look something up. */
    private val lookups = listOf(
        "google.com/search", "google.com/maps", "google.com/store", "youtube.com/results", "youtube.com/watch",
        "wikipedia.org/wiki", "amazon.com/s", "bing.com/search", "spotify.com/search",
    )

    /** Longer labels are content, such as a message in a list, rather than a button's name. */
    private const val MAX_BUTTON_WORDS = 6

    fun tapNeedsReview(label: String, viewId: String?, packageName: String): Boolean {
        if (riskyPackages.any { it in packageName }) return true
        if (words(viewId?.substringAfterLast('/')).any { it in riskyWords }) return true
        val labelWords = words(label)
        if (labelWords.size > MAX_BUTTON_WORDS) return labelWords.first() in riskyWords
        return labelWords.any { it in riskyWords } || riskyPhrases.any { it in label.lowercase() }
    }

    /** Pressing Enter in a field sends or submits it, except in search and address bars. */
    fun isSearchField(label: String, viewId: String?): Boolean =
        (words(viewId?.substringAfterLast('/')) + words(label)).any { it in searchWords }

    /**
     * Front pages and lookups open at once. Any other address could carry what's on screen to a
     * stranger, if a page talked the model into opening it. [site] is the domain that somebody
     * registered, such as bbc.co.uk, or null if there is none.
     */
    fun linkNeedsReview(link: HttpUrl, site: String?): Boolean {
        val isFrontPage = link.toString() in listOf("${link.scheme}://$site/", "${link.scheme}://www.$site/")
        return !isFrontPage && lookups.none { "$site${link.encodedPath}/".startsWith("$it/") }
    }

    private fun wordList(vararg lines: String): Set<String> = lines.flatMap { it.split(' ') }.toSet()

    // Marks count as part of a word: scripts such as Hindi's write vowels with them.
    private fun words(text: String?): List<String> = text.orEmpty()
        .replace(Regex("([a-z])([A-Z])"), "$1 $2")
        .lowercase()
        .split(Regex("[^\\p{L}\\p{M}\\p{N}\\u200C\\u200D]+"))
        .filter { it.isNotEmpty() }
}
