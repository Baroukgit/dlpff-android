package app.dlpff

import android.content.ContentValues
import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.webkit.MimeTypeMap
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {
    private val scope = MainScope()
    private val pid = "dlpff-job"
    private var url = ""
    private var title = "video"
    private lateinit var initJob: Job
    private lateinit var link: EditText
    private lateinit var name: EditText
    private lateinit var info: TextView
    private lateinit var status: TextView
    private lateinit var panel: LinearLayout
    private lateinit var actions: RadioGroup
    private lateinit var bar: ProgressBar
    private lateinit var btnAnalyze: Button
    private lateinit var btnGo: Button
    private lateinit var btnStop: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        link = findViewById(R.id.link)
        name = findViewById(R.id.name)
        info = findViewById(R.id.info)
        status = findViewById(R.id.status)
        status.setTextIsSelectable(true)
        panel = findViewById(R.id.panel)
        actions = findViewById(R.id.actions)
        bar = findViewById(R.id.bar)
        btnAnalyze = findViewById(R.id.btnAnalyze)
        btnGo = findViewById(R.id.btnGo)
        btnStop = findViewById(R.id.btnStop)

        initJob = scope.launch {
            status.text = "Préparation des outils (première fois : un moment)…"
            try {
                withContext(Dispatchers.IO) {
                    YoutubeDL.getInstance().init(application)
                    FFmpeg.getInstance().init(application)
                }
                // YouTube et TikTok changent souvent : on met yt-dlp à jour à chaque démarrage.
                status.text = "Mise à jour de yt-dlp (quelques secondes)…"
                try {
                    withContext(Dispatchers.IO) {
                        YoutubeDL.getInstance().updateYoutubeDL(application, YoutubeDL.UpdateChannel.STABLE)
                    }
                } catch (e: Exception) {
                    // hors connexion : on garde la version intégrée
                }
                status.text = "Prêt."
            } catch (e: Exception) {
                status.text = "Erreur d'initialisation : ${e.message}"
            }
        }
        btnAnalyze.setOnClickListener { analyze() }
        btnGo.setOnClickListener { go() }
        btnStop.setOnClickListener { YoutubeDL.getInstance().destroyProcessById(pid) }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    // Lien reçu par « Partager » depuis YouTube, un navigateur, etc.
    private fun handleIntent(i: Intent?) {
        if (i?.action != Intent.ACTION_SEND) return
        val text = i.getStringExtra(Intent.EXTRA_TEXT) ?: return
        Regex("https?://\\S+").find(text)?.let {
            link.setText(it.value)
            analyze()
        }
    }

    private fun busy(b: Boolean) {
        btnAnalyze.isEnabled = !b
        btnGo.isEnabled = !b
        btnStop.visibility = if (b) View.VISIBLE else View.GONE
    }

    private fun analyze() {
        val u = Regex("https?://\\S+").find(link.text.toString())?.value
        if (u == null) {
            status.text = "Collez un lien qui commence par http."
            return
        }
        busy(true)
        bar.isIndeterminate = true
        status.text = "Analyse en cours…"
        scope.launch {
            try {
                initJob.join()
                val req = YoutubeDLRequest(u).apply { addOption("--no-playlist") }
                val data = withContext(Dispatchers.IO) { YoutubeDL.getInstance().getInfo(req) }
                url = u
                title = data.title ?: "video"
                info.text = "🎬 $title\n⏱ ${fmt((data.duration ?: 0).toLong())}"
                panel.visibility = View.VISIBLE
                name.setText("")
                status.text = "Choisissez une action puis « Lancer »."
            } catch (e: Exception) {
                panel.visibility = View.GONE
                status.text = "❌ ${lastLine(e)}"
            } finally {
                bar.isIndeterminate = false
                busy(false)
            }
        }
    }

    private fun go() {
        val mode = when (actions.checkedRadioButtonId) {
            R.id.rbAudio -> "a"
            R.id.rbMute -> "v"
            else -> "va"
        }
        val base = clean(name.text.toString().ifBlank { title }) + if (mode == "v") "_muet" else ""
        val tmp = File(getExternalFilesDir(null), "tmp").apply { deleteRecursively(); mkdirs() }
        val req = YoutubeDLRequest(url).apply {
            addOption("--no-playlist")
            addOption("-P", tmp.absolutePath)
            addOption("-o", "media.%(ext)s")
            addOption("--embed-metadata")
            when (mode) {
                "a" -> {
                    addOption("-f", "ba/b")
                    addOption("-S", "acodec:aac")
                    addOption("-x")
                    addOption("--audio-format", "m4a")
                }
                "v" -> {
                    addOption("-f", "bv")
                    addOption("-S", "res:1080,vcodec:h264")
                }
                else -> {
                    addOption("-f", "bv*+ba/b")
                    addOption("-S", "res:1080,vcodec:h264,acodec:aac")
                    addOption("--merge-output-format", "mp4")
                }
            }
        }
        busy(true)
        bar.progress = 0
        status.text = "⏳ Téléchargement…"
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    YoutubeDL.getInstance().execute(req, processId = pid, callback = { p, _, _ ->
                        runOnUiThread {
                            if (p >= 0) {
                                bar.progress = p.toInt()
                                status.text = "⏳ ${p.toInt()} %"
                            } else {
                                status.text = "⏳ Préparation…"
                            }
                        }
                    })
                }
                val out = tmp.listFiles()
                    ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
                    ?.maxByOrNull { it.length() } ?: error("aucun fichier reçu")
                val saved = withContext(Dispatchers.IO) { publish(out, base) }
                bar.progress = 100
                status.text = "✅ Enregistré dans Téléchargements/dlpff : $saved"
            } catch (e: Exception) {
                status.text = "❌ ${lastLine(e)}"
            } finally {
                tmp.deleteRecursively()
                busy(false)
            }
        }
    }

    // Copie le fichier dans le dossier public « Téléchargements/dlpff » (visible dans Fichiers, Galerie…).
    private fun publish(f: File, base: String): String {
        val fileName = "$base.${f.extension}"
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension) ?: "application/octet-stream"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/dlpff")
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("enregistrement impossible")
        contentResolver.openOutputStream(uri)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
        return fileName
    }

    private fun clean(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\n\\r]"), "_").trim(' ', '.').take(80).ifEmpty { "media" }

    private fun lastLine(e: Exception) = e.message?.lines()?.filter { it.isNotBlank() }?.takeLast(3)?.joinToString("\n")
        ?: e.toString()

    private fun fmt(sec: Long): String {
        val h = sec / 3600
        val m = sec % 3600 / 60
        val s = sec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
