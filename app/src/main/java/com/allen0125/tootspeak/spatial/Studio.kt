package com.allen0125.tootspeak.spatial

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import com.allen0125.tootspeak.model.LearningStage
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.launch
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity
import java.io.File
import kotlinx.coroutines.*

class StudioApplication : Application() {
    internal val studio by lazy { Studio(this) }
    override fun onCreate() {
        super.onCreate()
        launch(::mainRoom)
    }

    private fun mainRoom(scope: SpatialAppScope) = with(scope) {
        DefaultWindowContainer { StudioRoom(studio) }
    }
}

class StudioActivity : SpatialLaunchActivity() {
    private val studio get() = (application as StudioApplication).studio
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { studio.import(it) }
    }
    private val mic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val action = onGranted
        onGranted = null
        if (ok) action?.invoke() else studio.notice = "麦克风权限已关闭，可在系统设置中为 Toot Speak 开启。"
    }
    private var onGranted: (() -> Unit)? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        studio.pick = { picker.launch(arrayOf("*/*")) }
        studio.withMic = { action ->
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) action()
            else {
                onGranted = action
                mic.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }
    override fun onStop() { studio.stop(); super.onStop() }
    override fun onDestroy() {
        studio.pick = null
        studio.withMic = null
        onGranted = null
        super.onDestroy()
    }
}

internal class Studio(private val app: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val library = CourseLibrary(app)
    private val prefs = app.getSharedPreferences("study", 0)
    var courses by mutableStateOf(emptyList<StudyLesson>())
    var selected by mutableStateOf<StudyLesson?>(null)
    var stage by mutableStateOf(LearningStage.IMMERSION)
    var line by mutableIntStateOf(0)
    var shelf by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var notice by mutableStateOf("")
    var voice by mutableStateOf<VoiceState?>(null)
    var caption by mutableStateOf("")
    var secret by mutableStateOf("")
    var setup by mutableStateOf(false)
    var prior by mutableStateOf("")
    var roundNumber by mutableIntStateOf(1)
    var playing by mutableStateOf(false)
    var recording by mutableStateOf(false)
    var hasRecording by mutableStateOf(false)
    var pick: (() -> Unit)? = null
    var withMic: ((() -> Unit) -> Unit)? = null
    private var coach: RealtimeCoach? = null
    private var recorder: MediaRecorder? = null
    private var take: File? = null
    private val playback = Playback { error -> playing = false; if (error != null) notice = error }

    val lesson get() = selected?.lesson
    val sentences get() = lesson?.contentSentences.orEmpty()
    val sentence get() = sentences.getOrNull(line)
    val drill get() = if (stage == LearningStage.RETELLING) Drill.RETELL else Drill.RECITE
    val active get() = coach != null && voice !in listOf(null, VoiceState.ERROR, VoiceState.REVIEWED)
    val round get() = Round(drill, roundNumber, sentences.joinToString("\n") { it.text }, prior)
    private val progressKey get() = "${lesson?.id}.${drill.name}"

    init { reload(null) }
    fun import(uri: Uri) = reload(uri)
    private fun reload(uri: Uri?) {
        if (busy) return
        stop()
        busy = true
        notice = ""
        scope.launch {
            try {
                val (id, loaded) = withContext(Dispatchers.IO) {
                    val id = uri?.let {
                        requireNotNull(app.contentResolver.openInputStream(it)) { "无法读取所选文件" }.use(library::install)
                    } ?: prefs.getString("course", null)
                    id to library.open()
                }
                courses = loaded
                select(loaded.firstOrNull { it.lesson.id == id } ?: loaded.first())
            } catch (e: Exception) { notice = e.localizedMessage ?: "课程读取失败" }
            finally { busy = false }
        }
    }
    fun select(course: StudyLesson) {
        stop()
        selected = course
        stage = LearningStage.entries.getOrNull(prefs.getInt("stage.${course.lesson.id}", 0)) ?: LearningStage.IMMERSION
        line = prefs.getInt("line.${course.lesson.id}", 0).coerceIn(0, sentences.lastIndex)
        prefs.edit().putString("course", course.lesson.id).apply()
        shelf = false
        loadRound()
    }
    fun move(target: LearningStage) {
        stop()
        stage = target
        shelf = false
        prefs.edit().putInt("stage.${lesson?.id}", target.ordinal).apply()
        loadRound()
    }
    fun seek(index: Int) {
        playback.stop()
        line = index.coerceIn(0, sentences.lastIndex)
        prefs.edit().putInt("line.${lesson?.id}", line).apply()
    }
    private fun loadRound() {
        roundNumber = prefs.getInt("round.$progressKey", 1)
        prior = prefs.getString("feedback.$progressKey", "").orEmpty()
        hasRecording = recordingFile().isFile
        caption = ""
        notice = ""
    }
    fun listen(single: Boolean, own: Boolean = false) {
        if (playing) { playback.stop(); return }
        val file = if (own) recordingFile() else selected?.audio ?: return
        notice = ""
        playback.play(file, if (single) sentence?.startTime ?: 0.0 else 0.0,
            if (single) sentence?.endTime else null)
        playing = notice.isEmpty()
    }
    fun startCoach() {
        if (active || selected == null) return
        if (secret.isBlank()) { setup = true; return }
        val request = round
        withMic?.invoke {
            stop()
            notice = ""
            coach = RealtimeCoach(request, { state, text -> voice = state; caption = text }) { feedback ->
                prior = feedback
                prefs.edit().putString("feedback.$progressKey", feedback)
                    .putInt("round.$progressKey", roundNumber + 1).apply()
            }.also { it.connect(secret) }
        }
    }
    fun tapRobot() {
        if (busy || shelf || setup || recording || lesson == null) return
        if (stage !in listOf(LearningStage.RECITATION, LearningStage.RETELLING)) {
            move(LearningStage.RECITATION)
            return
        }
        when {
            voice == VoiceState.REVIEWED -> next()
            active -> finish()
            else -> startCoach()
        }
    }
    fun finish() = coach?.finish()
    fun next() {
        stop()
        roundNumber++
        prefs.edit().putInt("round.$progressKey", roundNumber).apply()
        hasRecording = recordingFile().exists()
        caption = ""
    }
    private fun recordingFile() = File(app.filesDir, "takes/$progressKey.$roundNumber.m4a")
    fun record() {
        if (recording) { endTake(); return }
        withMic?.invoke {
            stop()
            val file = recordingFile()
            file.parentFile?.mkdirs()
            val temp = File.createTempFile("take-", ".m4a", file.parentFile)
            take = temp
            try {
                recorder = MediaRecorder(app).also {
                    recorder = it
                    it.setAudioSource(MediaRecorder.AudioSource.MIC)
                    it.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    it.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    it.setOutputFile(temp)
                    it.prepare()
                    it.start()
                }
                recording = true
                notice = ""
            } catch (_: Exception) {
                recorder?.release()
                recorder = null
                temp.delete()
                notice = "无法启动录音"
            }
        }
    }
    private fun endTake() {
        val rec = recorder ?: return
        try {
            rec.stop()
            check(take?.renameTo(recordingFile()) == true)
            hasRecording = true
        } catch (_: Exception) { notice = "录音过短或保存失败" }
        finally { rec.release(); recorder = null; recording = false; take?.delete(); take = null }
    }
    fun stop() {
        coach?.close(); coach = null
        if (voice != VoiceState.REVIEWED) caption = ""
        voice = null
        playback.stop()
        endTake()
    }
}
