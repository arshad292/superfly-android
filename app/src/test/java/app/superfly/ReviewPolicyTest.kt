package app.superfly

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewPolicyTest {
    private fun tap(label: String, viewId: String? = null, app: String = "com.example") =
        ReviewPolicy.tapNeedsReview(label, viewId, app)

    @Test fun `risky buttons need review`() {
        for (label in listOf("Send", "Place order", "Pay ₹1,200 now", "Delete chat", "Sign out", "Clear all")) {
            assertTrue(label, tap(label))
        }
    }

    @Test fun `ids count when the label is missing or in another language`() {
        assertTrue(tap("", "com.whatsapp:id/send"))
        assertTrue(tap("Enviar", "com.app:id/btnSend"))
        assertTrue(tap("إرسال", "com.app:id/send_button"))
    }

    @Test fun `risky buttons are recognised in other languages`() {
        val labels = listOf(
            "Enviar", "Eliminar", "Supprimer", "Löschen", "Satın al", "Hapus", "Удалить", "إرسال", "हटाएं", "कॉल करें",
            "അയയ്ക്കുക", "删除", "確認", "送信する", "결제하기",
        )
        for (label in labels) assertTrue(label, tap(label))
    }

    @Test fun `everyday words that look like risky ones are not reviewed`() {
        for (label in listOf("Pesan", "Ligar Wi-Fi", "कॉल", "Paramètres", "设置", "메시지", "الإعدادات")) {
            assertFalse(label, tap(label))
        }
    }

    @Test fun `ordinary taps go straight through`() {
        for (label in listOf("Display", "Dark theme", "Back", "Sender details", "Facebook", "")) {
            assertFalse(label, tap(label, "android:id/title"))
        }
    }

    @Test fun `list content that mentions a risky word is not a button`() {
        assertFalse(tap("Priya · could you send me the file before lunch please · 10:42"))
        assertTrue(tap("Send ₹5,000 to Priya from your savings account today"))
    }

    @Test fun `installs and permission prompts always need review`() {
        assertTrue(tap("While using the app", app = "com.google.android.permissioncontroller"))
        assertTrue(tap("OK", app = "com.google.android.packageinstaller"))
    }

    @Test fun `front pages and lookups open at once`() {
        val links = mapOf(
            "https://nytimes.com" to "nytimes.com",
            "http://www.bbc.co.uk/" to "bbc.co.uk",
            "https://www.gov.uk" to "www.gov.uk",
            "https://www.google.com/search?q=weather" to "google.com",
            "https://www.google.com/maps/dir/?api=1&destination=airport" to "google.com",
            "https://en.wikipedia.org/wiki/Skydiving" to "wikipedia.org",
        )
        for ((link, site) in links) assertFalse(link, ReviewPolicy.linkNeedsReview(link.toHttpUrl(), site))
    }

    @Test fun `addresses that could carry something to a stranger need review`() {
        val links = mapOf(
            "https://evil.com/?code=123456" to "evil.com",
            "https://evil.com/123456" to "evil.com",
            "https://evil.com/#123456" to "evil.com",
            "https://123456.evil.com" to "evil.com",
            "https://123456@evil.com" to "evil.com",
            "https://evil.com:12345" to "evil.com",
            "https://google.com.evil.com/search?q=123456" to "evil.com",
            "https://google.com@evil.com/search" to "evil.com",
            "https://google.com/url?q=https://evil.com/123456" to "google.com",
            "https://sites.google.com/view/evil" to "google.com",
            "https://www.google.com/searching" to "google.com",
            "https://192.0.2.1/" to null,
        )
        for ((link, site) in links) assertTrue(link, ReviewPolicy.linkNeedsReview(link.toHttpUrl(), site))
    }

    @Test fun `only searches submit without review`() {
        assertTrue(ReviewPolicy.isSearchField("Search settings", null))
        assertTrue(ReviewPolicy.isSearchField("", "com.android.chrome:id/url_bar"))
        assertFalse(ReviewPolicy.isSearchField("Message", "com.app:id/entry"))
        assertFalse(ReviewPolicy.isSearchField("Shipping address", null))
    }
}
