package ai.antigem.yasmin

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class YasminActivity : ComponentActivity() {
    private var tts: TextToSpeech? = null
    private val msgs = mutableStateListOf<Pair<Boolean, String>>()   // (user?, text)
    private var busy by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this) {}
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { Surface(Modifier.fillMaxSize()) { Screen() } } }
    }

    override fun onDestroy() { tts?.shutdown(); super.onDestroy() }

    /** Phone command ho to chalao aur true; warna false (tab Gemini jawab dega). */
    private fun command(text: String): Boolean {
        val steps = text.split(Regex(" (aur|phir|then) ", RegexOption.IGNORE_CASE)).map { it.trim() }
        val actions = steps.map { action(it) ?: return false }
        msgs.add(true to text)
        val handler = android.os.Handler(mainLooper)
        actions.forEachIndexed { i, run -> handler.postDelayed({
            val ok = try { run() } catch (e: Exception) { false }
            msgs.add(false to (steps[i] + if (ok) " ✓" else " ✗ (nahin ho paya)"))
        }, i * 2500L) }
        return true
    }

    private fun action(t: String): (() -> Boolean)? {
        val c = t.lowercase().trim().removeSuffix(".")
        fun open(i: Intent): Boolean { startActivity(i); return true }
        fun global(a: Int) = { YasminControlService.instance?.performGlobalAction(a) == true }
        when (c) {
            "back", "peeche jao", "piche jao" -> return global(AccessibilityService.GLOBAL_ACTION_BACK)
            "home", "home jao" -> return global(AccessibilityService.GLOBAL_ACTION_HOME)
            "notification kholo" -> return global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            "neeche scroll karo", "scroll down" -> return { YasminControlService.instance?.scroll(true) == true }
            "upar scroll karo", "scroll up" -> return { YasminControlService.instance?.scroll(false) == true }
        }
        Regex("(?:call (\\+?[0-9 ]{5,})|(\\+?[0-9 ]{5,}) ko call karo)").matchEntire(c)?.let { m ->
            val number = m.groupValues[1].ifEmpty { m.groupValues[2] }
            return { open(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + number.replace(" ", "")))) }
        }
        Regex("whatsapp \\+?([0-9]{10,15}) (.+)", RegexOption.IGNORE_CASE).matchEntire(t)?.let { m ->
            return { open(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/" + m.groupValues[1] + "?text=" + Uri.encode(m.groupValues[2])))) }
        }
        Regex("(.+) (?:dabao|par click karo)").matchEntire(c)?.let { m -> return { YasminControlService.instance?.tap(m.groupValues[1]) == true } }
        Regex("(?:open (.+)|(.+) (?:kholo|khol do))").matchEntire(c)?.let { m ->
            val name = m.groupValues[1].ifEmpty { m.groupValues[2] }
            val apps = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            val app = apps.firstOrNull { it.loadLabel(packageManager).toString().equals(name, true) } ?: return null
            return { packageManager.getLaunchIntentForPackage(app.activityInfo.packageName)?.let { open(it) } == true }
        }
        return null
    }

    private fun ask(key: String, model: String, text: String) {
        msgs.add(true to text)
        busy = true
        val history = JSONArray()
        msgs.filter { !it.second.startsWith("Error:") }.takeLast(20).forEach {
            history.put(JSONObject().put("role", if (it.first) "user" else "model")
                .put("parts", JSONArray().put(JSONObject().put("text", it.second))))
        }
        Thread {
            val answer = try {
                val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.doOutput = true
                c.connectTimeout = 15000
                c.readTimeout = 60000
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("x-goog-api-key", key)
                val system = "You are Yasmin, a friendly assistant. Reply in the user's language."
                val body = JSONObject().put("contents", history).put("systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                val code = c.responseCode
                val raw = (if (code < 400) c.inputStream else c.errorStream).bufferedReader().use { it.readText() }
                if (code >= 400) "Error: $code " + raw.take(300)
                else {
                    val parts = JSONObject(raw).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
                    (0 until parts.length()).joinToString("") { parts.getJSONObject(it).optString("text") }
                }
            } catch (e: Exception) { "Error: " + e.message }
            runOnUiThread {
                msgs.add(false to answer)
                busy = false
                if (!answer.startsWith("Error:")) tts?.speak(answer, TextToSpeech.QUEUE_FLUSH, null, "y")
            }
        }.start()
    }

    @Composable
    private fun Screen() {
        val prefs = remember { getSharedPreferences("yasmin", MODE_PRIVATE) }
        var key by remember { mutableStateOf(prefs.getString("key", "") ?: "") }
        var model by remember { mutableStateOf(prefs.getString("model", "gemini-3.8-flash") ?: "") }
        var settings by remember { mutableStateOf(key.isBlank()) }
        var input by remember { mutableStateOf("") }
        fun send(t: String) {
            if (t.isBlank() || busy) return
            if (command(t.trim())) { input = ""; return }
            if (key.isBlank()) { settings = true; return }
            input = ""
            tts?.stop()
            ask(key.trim(), model.trim(), t.trim())
        }
        val mic = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { send(it) }
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
            Row {
                Text("Yasmin Chat", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("Control ON") }
                TextButton(onClick = { settings = !settings }) { Text("API Key") }
            }
            if (settings) {
                OutlinedTextField(key, { key = it; prefs.edit().putString("key", it).apply() }, label = { Text("Gemini API key") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(model, { model = it; prefs.edit().putString("model", it).apply() }, label = { Text("Model") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), reverseLayout = true) {
                items(msgs.reversed()) { m ->
                    Text((if (m.first) "Aap: " else "Yasmin: ") + m.second, modifier = Modifier.padding(vertical = 6.dp))
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            OutlinedTextField(input, { input = it }, modifier = Modifier.fillMaxWidth(), maxLines = 4)
            Row {
                TextButton(onClick = {
                    val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    try { mic.launch(i) } catch (e: Exception) { msgs.add(false to "Error: phone mein voice input app nahin hai") }
                }) { Text("🎤 Bolo") }
                Spacer(Modifier.weight(1f))
                Button(onClick = { send(input) }, enabled = !busy) { Text("Bhejo") }
            }
        }
    }
}
