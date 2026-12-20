package ai.qiaomu.sip.android

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream

data class Article(val title: String, val link: String, val source: String, val description: String)

object FeedParser {
    fun opml(input: InputStream): List<String> {
        val parser = Xml.newPullParser().apply { setInput(input, null) }
        val urls = mutableListOf<String>()
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG && parser.name.equals("outline", true)) {
                parser.getAttributeValue(null, "xmlUrl")?.let { if (it.startsWith("https://")) urls.add(it) }
            }
        }
        return urls.distinct()
    }

    fun articles(input: InputStream, source: String): List<Article> {
        val parser = Xml.newPullParser().apply { setInput(input, null) }
        val result = mutableListOf<Article>()
        var depth = -1
        var title = ""
        var link = ""
        var description = ""
        var atom = false
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    if (depth < 0 && (parser.name == "item" || parser.name == "entry")) {
                        depth = parser.depth
                        atom = parser.name == "entry"
                        title = ""; link = ""; description = ""
                    } else if (depth >= 0 && parser.depth == depth + 1) {
                        when (parser.name) {
                            "title" -> title = parser.nextText().trim()
                            "link" -> {
                                if (atom) link = parser.getAttributeValue(null, "href") ?: ""
                                else link = parser.nextText().trim()
                            }
                            "description", "summary" -> description = parser.nextText().replace(Regex("<[^>]*>"), "").trim()
                        }
                    }
                }
                XmlPullParser.END_TAG -> if (depth == parser.depth && (parser.name == "item" || parser.name == "entry")) {
                    if (title.isNotBlank() && link.startsWith("https://")) result.add(Article(title, link, source, description))
                    depth = -1
                }
            }
        }
        return result
    }
}
