package com.sharan.tubenest

import android.content.Context
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** One download: a single video, a Short, or a whole playlist. */
class Job(
    val id: String,
    val url: String,
    val kind: String,        // "video" | "audio"
    val quality: String,     // "best" | "2160" | "1080" | "720" | "480" | "360"
    val audioFormat: String, // "mp3" | "m4a"
    val subs: Boolean,
    val sponsor: Boolean,
    val playlist: Boolean,
    var title: String,
    var thumb: String,
    val created: Long = System.currentTimeMillis(),
) {
    @Volatile var status = "queued"     // queued | running | done | error | cancelled
    @Volatile var progress = 0f
    @Volatile var eta = -1L
    @Volatile var stage = "Waiting in line"
    @Volatile var error = ""
    @Volatile var item = ""             // "3 of 20" for playlists
    val files = mutableListOf<JSONObject>()

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("url", url); put("kind", kind); put("quality", quality)
        put("audioFormat", audioFormat); put("playlist", playlist)
        put("title", title); put("thumb", thumb); put("created", created)
        put("status", status); put("progress", progress.toDouble()); put("eta", eta)
        put("stage", stage); put("error", error); put("item", item)
        put("files", JSONArray(files))
    }
}

object Engine {
    private const val TAG = "TubeNest"
    lateinit var app: Context
    @Volatile var ready = false
    @Volatile var initError = ""
    @Volatile var updating = false

    val jobs = mutableListOf<Job>()                 // newest first, this session's queue
    private val seq = AtomicInteger(0)
    private val pool: ExecutorService = Executors.newFixedThreadPool(2)
    private val bg: ExecutorService = Executors.newCachedThreadPool()

    /** The screen listens for events here (progress, done, engine state). */
    @Volatile var listener: ((JSONObject) -> Unit)? = null

    fun emit(type: String, data: JSONObject = JSONObject()) {
        data.put("type", type)
        listener?.invoke(data)
    }

    fun start(ctx: Context) {
        app = ctx.applicationContext
        bg.execute {
            try {
                YoutubeDL.getInstance().init(app)
                FFmpeg.getInstance().init(app)
                ready = true
                emit("engine", engineState())
                autoUpdate()
            } catch (e: Throwable) {
                Log.e(TAG, "init failed", e)
                initError = e.message ?: e.toString()
                emit("engine", engineState())
            }
        }
    }

    private val prefs get() = app.getSharedPreferences("tubenest", Context.MODE_PRIVATE)

    fun engineState(): JSONObject = JSONObject().apply {
        put("ready", ready); put("error", initError); put("updating", updating)
        put("version", if (ready) (YoutubeDL.getInstance().versionName(app) ?: "") else "")
        put("lastUpdate", prefs.getLong("lastUpdate", 0L))
    }

    /** YouTube changes often; keep yt-dlp fresh (at most once a day, automatically). */
    private fun autoUpdate() {
        val last = prefs.getLong("lastUpdate", 0L)
        if (System.currentTimeMillis() - last > 20 * 3600 * 1000L) updateEngine()
    }

    fun updateEngine() {
        if (updating || !ready) return
        updating = true
        emit("engine", engineState())
        bg.execute {
            var msg: String
            try {
                val st = YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel._STABLE)
                prefs.edit().putLong("lastUpdate", System.currentTimeMillis()).apply()
                msg = if (st == YoutubeDL.UpdateStatus.DONE) "Engine updated" else "Engine already up to date"
            } catch (e: Throwable) {
                Log.e(TAG, "update failed", e)
                msg = "Update failed: " + (e.message ?: "no internet?").take(120)
            }
            updating = false
            emit("engine", engineState().put("toast", msg))
        }
    }

    // ---------- Look up a link before downloading ----------

    fun probe(reqId: String, url: String, playlist: Boolean) {
        bg.execute {
            val out = JSONObject().put("reqId", reqId)
            try {
                waitReady()
                val r = YoutubeDLRequest(url)
                r.addOption("--dump-single-json")
                r.addOption("--flat-playlist")
                r.addOption("--skip-download")
                r.addOption("--no-warnings")
                r.addOption(if (playlist) "--yes-playlist" else "--no-playlist")
                val res = YoutubeDL.getInstance().execute(r, "probe-$reqId")
                out.put("ok", true).put("info", summarise(JSONObject(res.out), url))
            } catch (e: Throwable) {
                out.put("ok", false).put("error", friendly(e))
            }
            emit("probe", out)
        }
    }

    // ---------- Search YouTube inside the app ----------

    /** Runs a YouTube search (a results URL the screen builds) and returns items [start..end]. */
    fun search(reqId: String, url: String, start: Int, end: Int) {
        bg.execute {
            val out = JSONObject().put("reqId", reqId).put("start", start)
            try {
                waitReady()
                val r = YoutubeDLRequest(url)
                r.addOption("--dump-single-json")
                r.addOption("--flat-playlist")
                r.addOption("--skip-download")
                r.addOption("--no-warnings")
                r.addOption("--playlist-items", "$start:$end")
                val res = YoutubeDL.getInstance().execute(r, "search-$reqId")
                out.put("ok", true).put("items", searchItems(JSONObject(res.out)))
            } catch (e: Throwable) {
                out.put("ok", false).put("error", friendly(e))
            }
            emit("search", out)
        }
    }

    // ---------- Key takeaways: fetch the talk's own captions, chapters and description ----------

    fun notes(reqId: String, url: String) {
        bg.execute {
            val out = JSONObject().put("reqId", reqId)
            val dir = File(app.cacheDir, "notes/$reqId").apply { mkdirs() }
            try {
                waitReady()
                val r = YoutubeDLRequest(url)
                r.addOption("-o", dir.absolutePath + "/v.%(ext)s")
                r.addOption("--skip-download")
                r.addOption("--no-playlist")
                r.addOption("--no-warnings")
                r.addOption("--ignore-errors")
                r.addOption("--write-info-json")
                r.addOption("--write-subs"); r.addOption("--write-auto-subs")
                r.addOption("--sub-langs", "en,en-US,en-GB,en-IN,en-orig,hi")
                r.addOption("--sub-format", "vtt")
                var failure: Throwable? = null
                // A missing caption track can make yt-dlp exit with an error; the info file is still useful.
                try { YoutubeDL.getInstance().execute(r, "notes-$reqId") } catch (e: Throwable) { failure = e }
                val info = File(dir, "v.info.json")
                if (!info.exists()) throw failure ?: IllegalStateException("Couldn't read this video")
                val j = JSONObject(info.readText())
                val chapters = JSONArray()
                j.optJSONArray("chapters")?.let { c ->
                    for (i in 0 until c.length()) c.optJSONObject(i)?.let {
                        chapters.put(JSONObject().put("start", it.optDouble("start_time", 0.0)).put("title", it.optString("title")))
                    }
                }
                val order = listOf("en", "en-US", "en-GB", "en-IN", "en-orig", "hi")
                val subs = dir.listFiles { f -> f.name.endsWith(".vtt") }?.toList() ?: emptyList()
                val pick = order.firstNotNullOfOrNull { l -> subs.find { it.name == "v.$l.vtt" } } ?: subs.firstOrNull()
                out.put("ok", true)
                    .put("id", j.optString("id")).put("title", j.optString("title"))
                    .put("channel", j.optString("channel", j.optString("uploader", "")))
                    .put("duration", j.optDouble("duration", 0.0))
                    .put("description", j.optString("description").take(6000))
                    .put("chapters", chapters)
                    .put("lang", pick?.name?.removePrefix("v.")?.removeSuffix(".vtt") ?: "")
                    .put("vtt", pick?.readText()?.take(3_000_000) ?: "")
            } catch (e: Throwable) {
                out.put("ok", false).put("error", friendly(e))
            } finally {
                dir.deleteRecursively()
            }
            emit("notes", out)
        }
    }

    private fun searchItems(j: JSONObject): JSONArray {
        val list = JSONArray()
        val entries = j.optJSONArray("entries") ?: return list
        for (i in 0 until entries.length()) {
            val e = entries.optJSONObject(i) ?: continue
            val id = e.optString("id")
            val u = e.optString("url")
            // Only real videos and Shorts (skip channels and playlists mixed into results).
            if (id.length != 11 || !(u.contains("watch?v=") || u.contains("/shorts/"))) continue
            list.put(JSONObject()
                .put("id", id).put("url", u)
                .put("title", e.optString("title"))
                .put("channel", e.optString("channel", e.optString("uploader", "")))
                .put("duration", e.optDouble("duration", 0.0))
                .put("views", e.optLong("view_count", 0))
                .put("live", e.optString("live_status") == "is_live" || e.optString("live_status") == "is_upcoming")
                .put("isShort", u.contains("/shorts/"))
                .put("thumb", "https://i.ytimg.com/vi/$id/mqdefault.jpg"))
        }
        return list
    }

    private fun summarise(j: JSONObject, url: String): JSONObject {
        val s = JSONObject()
        val isList = j.optString("_type") == "playlist" || j.has("entries")
        s.put("title", j.optString("title", url))
        s.put("uploader", j.optString("uploader", j.optString("channel", "")))
        s.put("duration", j.optDouble("duration", 0.0))
        s.put("views", j.optLong("view_count", 0))
        s.put("isPlaylist", isList)
        var thumb = j.optString("thumbnail", "")
        if (isList) {
            val entries = j.optJSONArray("entries") ?: JSONArray()
            s.put("count", j.optInt("playlist_count", entries.length()))
            val list = JSONArray()
            for (i in 0 until minOf(entries.length(), 60)) {
                val e = entries.optJSONObject(i) ?: continue
                list.put(JSONObject().put("title", e.optString("title")).put("duration", e.optDouble("duration", 0.0)))
                if (thumb.isEmpty()) thumb = lastThumb(e)
            }
            s.put("entries", list)
        }
        if (thumb.isEmpty()) thumb = lastThumb(j)
        s.put("thumb", thumb)
        // Which resolutions really exist, so the screen only offers real choices.
        val heights = sortedSetOf<Int>()
        val formats = j.optJSONArray("formats")
        if (formats != null) for (i in 0 until formats.length()) {
            val f = formats.optJSONObject(i) ?: continue
            val h = f.optInt("height", 0)
            if (h > 0 && f.optString("vcodec") != "none") heights.add(h)
        }
        s.put("heights", JSONArray(heights.toList()))
        val w = j.optInt("width", 0); val h = j.optInt("height", 0)
        s.put("isShort", url.contains("/shorts/") || (w in 1 until h))
        return s
    }

    private fun lastThumb(o: JSONObject): String {
        val t = o.optJSONArray("thumbnails") ?: return o.optString("thumbnail", "")
        return if (t.length() > 0) t.optJSONObject(t.length() - 1)?.optString("url", "") ?: "" else ""
    }

    // ---------- Queue ----------

    fun enqueue(spec: JSONObject): Job {
        val job = Job(
            id = "j" + System.currentTimeMillis() + "-" + seq.incrementAndGet(),
            url = spec.getString("url"),
            kind = spec.optString("kind", "video"),
            quality = spec.optString("quality", "best"),
            audioFormat = spec.optString("audioFormat", "mp3"),
            subs = spec.optBoolean("subs", false),
            sponsor = spec.optBoolean("sponsor", false),
            playlist = spec.optBoolean("playlist", false),
            title = spec.optString("title", "").ifEmpty { spec.getString("url") },
            thumb = spec.optString("thumb", ""),
        )
        synchronized(jobs) { jobs.add(0, job) }
        emit("job", job.toJson())
        DownloadService.kick(app)
        pool.execute { run(job) }
        return job
    }

    fun activeCount() = synchronized(jobs) { jobs.count { it.status == "queued" || it.status == "running" } }

    fun cancel(id: String) {
        val job = synchronized(jobs) { jobs.find { it.id == id } } ?: return
        if (job.status == "queued") {
            job.status = "cancelled"; job.stage = "Cancelled"
        } else if (job.status == "running") {
            job.status = "cancelled"; job.stage = "Cancelled"
            YoutubeDL.getInstance().destroyProcessById(id)
        }
        emit("job", job.toJson())
        DownloadService.kick(app)
    }

    fun clearFinished() {
        synchronized(jobs) { jobs.removeAll { it.status != "queued" && it.status != "running" } }
    }

    private fun waitReady() {
        var n = 0
        while (!ready && n < 600) {
            if (initError.isNotEmpty()) throw IllegalStateException("Engine failed to start: $initError")
            Thread.sleep(200); n++
        }
        while (updating && n < 900) { Thread.sleep(200); n++ }
    }

    private fun run(job: Job) {
        if (job.status == "cancelled") return
        val dir = File(app.getExternalFilesDir(null) ?: app.filesDir, "work/${job.id}").apply { mkdirs() }
        try {
            waitReady()
            job.status = "running"; job.stage = "Connecting"
            emit("job", job.toJson())

            // Fill in the title and picture for links added in a batch.
            if (job.thumb.isEmpty() && !job.playlist) quickTitle(job)

            val r = YoutubeDLRequest(job.url)
            val name = if (job.playlist) "%(playlist_index)03d - %(title).80B [%(id)s].%(ext)s"
                       else "%(title).90B [%(id)s].%(ext)s"
            val sub = if (job.playlist) "%(playlist_title).60B/" else ""
            r.addOption("-o", dir.absolutePath + "/" + sub + name)
            r.addOption(if (job.playlist) "--yes-playlist" else "--no-playlist")
            r.addOption("--no-mtime")
            r.addOption("--no-warnings")
            r.addOption("-N", 4)
            r.addOption("--embed-metadata")
            if (job.playlist) r.addOption("--ignore-errors")
            if (job.kind == "audio") {
                r.addOption("-f", "ba/b")
                r.addOption("-x")
                r.addOption("--audio-format", job.audioFormat)
                r.addOption("--audio-quality", "0")
                r.addOption("--embed-thumbnail")
            } else {
                r.addOption("-f", "bv*+ba/b")
                val res = if (job.quality == "best") "res" else "res:${job.quality}"
                r.addOption("-S", "$res,ext:mp4:m4a")
                r.addOption("--merge-output-format", "mp4")
                if (job.subs) {
                    r.addOption("--write-subs"); r.addOption("--write-auto-subs")
                    r.addOption("--sub-langs", "en.*,hi")
                    r.addOption("--embed-subs")
                }
            }
            if (job.sponsor) r.addOption("--sponsorblock-remove", "sponsor,selfpromo,interaction")

            var lastEmit = 0L
            YoutubeDL.getInstance().execute(r, job.id) { p, eta, line ->
                if (job.status == "cancelled") return@execute
                job.progress = p.coerceIn(0f, 100f); job.eta = eta
                stageFrom(line)?.let { job.stage = it }
                Regex("item (\\d+) of (\\d+)").find(line)?.let { job.item = "${it.groupValues[1]} of ${it.groupValues[2]}" }
                val now = System.currentTimeMillis()
                if (now - lastEmit > 400) { lastEmit = now; emit("job", job.toJson()); DownloadService.kick(app) }
            }
            if (job.status == "cancelled") return
            job.stage = "Saving to your phone"; emit("job", job.toJson())
            val made = dir.walkTopDown().filter { it.isFile && keep(it) }.toList()
            if (made.isEmpty()) throw IllegalStateException("Nothing was downloaded")
            for (f in made) job.files.add(Saver.publish(app, f, job.kind == "audio", if (job.playlist) f.parentFile?.name else null))
            job.status = "done"; job.progress = 100f; job.stage = "Saved"
            History.add(job)
            DownloadService.notifyDone(app, job)
        } catch (e: YoutubeDL.CanceledException) {
            job.status = "cancelled"; job.stage = "Cancelled"
        } catch (e: Throwable) {
            if (job.status != "cancelled") {
                Log.e(TAG, "job failed", e)
                job.status = "error"; job.error = friendly(e); job.stage = "Failed"
            }
        } finally {
            dir.deleteRecursively()
            emit("job", job.toJson())
            DownloadService.kick(app)
        }
    }

    private fun quickTitle(job: Job) {
        try {
            val r = YoutubeDLRequest(job.url)
            r.addOption("--print", "%(title)s\n%(thumbnail)s")
            r.addOption("--skip-download"); r.addOption("--no-playlist"); r.addOption("--no-warnings")
            val lines = YoutubeDL.getInstance().execute(r, job.id + "-t").out.trim().lines()
            if (lines.isNotEmpty() && lines[0].isNotBlank()) job.title = lines[0]
            if (lines.size > 1) job.thumb = lines[1]
            emit("job", job.toJson())
        } catch (_: Throwable) { }
    }

    private fun keep(f: File): Boolean {
        val n = f.name.lowercase()
        return !(n.endsWith(".part") || n.endsWith(".ytdl") || n.endsWith(".vtt") || n.endsWith(".srt") ||
            n.endsWith(".webp") || n.endsWith(".jpg") || n.endsWith(".png") || n.endsWith(".json") || n.contains(".temp."))
    }

    private fun stageFrom(line: String): String? = when {
        line.startsWith("[download]") && line.contains("Destination") -> "Downloading"
        line.startsWith("[download]") && line.contains("%") -> "Downloading"
        line.startsWith("[Merger]") -> "Joining video + sound"
        line.startsWith("[ExtractAudio]") -> "Making audio file"
        line.startsWith("[EmbedSubtitle]") -> "Adding subtitles"
        line.startsWith("[EmbedThumbnail]") -> "Adding cover art"
        line.startsWith("[SponsorBlock]") || line.startsWith("[ModifyChapters]") -> "Skipping sponsors"
        line.startsWith("[youtube]") -> "Reading video page"
        else -> null
    }

    fun friendly(e: Throwable): String {
        val m = e.message ?: e.toString()
        val err = m.lines().lastOrNull { it.contains("ERROR") } ?: m.lines().firstOrNull { it.isNotBlank() } ?: m
        val clean = err.replace(Regex("^.*?ERROR:\\s*"), "").trim()
        return when {
            clean.contains("Sign in to confirm", true) -> "YouTube asked to confirm you're not a bot. Try again later, or switch Wi-Fi/mobile data."
            clean.contains("Private video", true) -> "This video is private."
            clean.contains("members-only", true) || clean.contains("Join this channel", true) -> "Members-only video."
            clean.contains("Unsupported URL", true) -> "That doesn't look like a video link."
            clean.contains("Unable to download", true) && clean.contains("HTTP Error 403") ->
                "YouTube refused the download (403). Tap Update engine in Settings, then retry."
            else -> clean.take(220)
        }
    }
}

/** Downloaded files kept across app restarts. */
object History {
    private val prefs get() = Engine.app.getSharedPreferences("tubenest", Context.MODE_PRIVATE)

    @Synchronized fun all(): JSONArray = JSONArray(prefs.getString("history", "[]"))

    @Synchronized fun add(job: Job) {
        val arr = all()
        val item = JSONObject().put("id", job.id).put("title", job.title).put("thumb", job.thumb)
            .put("kind", job.kind).put("url", job.url).put("when", System.currentTimeMillis())
            .put("playlist", job.playlist).put("files", JSONArray(job.files))
        val out = JSONArray().put(item)
        for (i in 0 until minOf(arr.length(), 499)) out.put(arr.get(i))
        prefs.edit().putString("history", out.toString()).apply()
    }

    @Synchronized fun remove(id: String) {
        val arr = all(); val out = JSONArray()
        for (i in 0 until arr.length()) if (arr.getJSONObject(i).optString("id") != id) out.put(arr.get(i))
        prefs.edit().putString("history", out.toString()).apply()
    }
}
