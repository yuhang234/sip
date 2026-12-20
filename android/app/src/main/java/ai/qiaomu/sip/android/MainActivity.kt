package ai.qiaomu.sip.android

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.*
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val feeds = linkedSetOf<String>()
    private val entries = mutableListOf<Article>()
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private val prefs by lazy { getSharedPreferences("subscriptions", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        feeds.addAll(prefs.getStringSet("urls", emptySet()) ?: emptySet())
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20, 20, 20, 0); setBackgroundColor(Color.WHITE) }
        val header = TextView(this).apply { text = "Sip · 细品"; textSize = 26f; setTextColor(Color.rgb(180, 69, 8)) }
        root.addView(header)
        val input = EditText(this).apply { hint = "https://… RSS / Atom"; inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI; setSingleLine(true) }
        root.addView(input)
        val actions = LinearLayout(this)
        val add = Button(this).apply { text = "添加订阅"; setOnClickListener {
            val url = input.text.toString().trim()
            if (url.startsWith("https://") && feeds.add(url)) { save(); input.text.clear(); refresh() }
            else Toast.makeText(this@MainActivity, "请输入新的 HTTPS 订阅地址", Toast.LENGTH_SHORT).show()
        } }
        val importButton = Button(this).apply { text = "导入 OPML"; setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "*/*"; addCategory(Intent.CATEGORY_OPENABLE) }, 1)
        } }
        val reload = Button(this).apply { text = "刷新"; setOnClickListener { refresh() } }
        for (button in listOf(add, importButton, reload)) actions.addView(button, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(actions)
        status = TextView(this).apply { text = "${feeds.size} 个订阅"; setPadding(0, 12, 0, 12) }
        root.addView(status)
        val scroll = ScrollView(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        refresh()
    }

    private fun save() { prefs.edit().putStringSet("urls", feeds.toSet()).apply() }

    private fun refresh() {
        val snapshot = feeds.toList()
        status.text = "正在刷新 ${snapshot.size} 个订阅…"
        worker.execute {
            val found = mutableListOf<Article>()
            var failures = 0
            for (feed in snapshot) {
                try {
                    val connection = URL(feed).openConnection() as HttpURLConnection
                    connection.connectTimeout = 10000
                    connection.readTimeout = 15000
                    connection.setRequestProperty("User-Agent", "SipAndroid/0.1")
                    try { connection.inputStream.use { found.addAll(FeedParser.articles(it, feed)) } }
                    finally { connection.disconnect() }
                } catch (_: Exception) { failures++ }
            }
            runOnUiThread {
                entries.clear(); entries.addAll(found.distinctBy { it.link })
                status.text = "${snapshot.size} 个订阅 · ${entries.size} 篇文章${if (failures > 0) " · $failures 个加载失败" else ""}"
                render()
            }
        }
    }

    private fun render() {
        list.removeAllViews()
        if (entries.isEmpty()) list.addView(TextView(this).apply { text = "添加 RSS / Atom 地址或导入 OPML 开始阅读。"; textSize = 17f })
        entries.forEach { article ->
            val item = TextView(this).apply {
                text = "${article.title}\n${article.source}\n${article.description.take(180)}"
                textSize = 17f
                setTextColor(Color.rgb(25, 29, 35))
                setPadding(8, 20, 8, 20)
                setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(article.link))) }
            }
            list.addView(item)
            list.addView(View(this).apply { setBackgroundColor(Color.LTGRAY) }, LinearLayout.LayoutParams(-1, 1))
        }
    }

    @Deprecated("Uses the platform document picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 1 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        worker.execute {
            try {
                val imported = contentResolver.openInputStream(uri)?.use { FeedParser.opml(it) } ?: emptyList()
                runOnUiThread { feeds.addAll(imported); save(); refresh(); Toast.makeText(this, "导入 ${imported.size} 个 HTTPS 订阅", Toast.LENGTH_SHORT).show() }
            } catch (_: Exception) { runOnUiThread { Toast.makeText(this, "OPML 读取失败", Toast.LENGTH_SHORT).show() } }
        }
    }

    override fun onDestroy() { worker.shutdownNow(); super.onDestroy() }
}
