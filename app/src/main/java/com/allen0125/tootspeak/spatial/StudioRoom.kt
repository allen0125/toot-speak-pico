package com.allen0125.tootspeak.spatial

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialTapGesture
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.allen0125.tootspeak.model.DictationDiffEngine
import com.allen0125.tootspeak.model.LearningStage
import com.pico.spatial.ui.design.*
import com.pico.spatial.ui.design.windows.Toolbar
import com.pico.spatial.ui.foundation.content.SpatialView
import kotlinx.coroutines.delay

@Composable
internal fun StudioRoom(studio: Studio) {
    val context = LocalContext.current
    var robot by remember { mutableStateOf<TootRobot?>(null) }
    LaunchedEffect(robot, studio.voice) {
        val model = robot ?: return@LaunchedEffect
        while (true) {
            model.pose(studio.voice, android.os.SystemClock.uptimeMillis() / 1000.0)
            delay(if (studio.voice == VoiceState.SPEAKING) 40 else 85)
        }
    }
    PicoTheme {
        SpatialView(modifier = Modifier.fillMaxSize().pointerInput(robot) {
            val target = robot ?: return@pointerInput
            detectSpatialTapGesture(context = context, targetedToEntity = TargetEntity.hit(target)) {
                studio.tapRobot()
            }
        }, initial = { content, mounts ->
            val model = TootRobot()
            model.place(-.26f, .025f, .085f)
            content.addEntity(model)
            robot = model
            mounts.entity("lectern")?.let { it.place(.12f, 0f, -.03f); content.addEntity(it) }
            mounts.entity("voice")?.let { it.place(-.26f, -.19f, .065f); content.addEntity(it) }
        }, attachments = {
            AttachmentPanel("lectern") { PicoTheme { LessonCard(studio) } }
            AttachmentPanel("voice") {
                PicoTheme {
                    Column(Modifier.width(280.dp).background(PicoTheme.colorScheme.fillSecondary,
                        RoundedCornerShape(24.dp)).padding(16.dp)) {
                        Text("啾啾", style = PicoTheme.typography.titleLarge)
                        Text(when {
                            studio.recording -> "正在本机录音"
                            studio.playing -> "正在听课文"
                            else -> when (studio.voice) {
                                VoiceState.CONNECTING -> "连接中"
                                VoiceState.LISTENING -> "在听你说"
                                VoiceState.THINKING -> "思考中"
                                VoiceState.SPEAKING -> "正在说话"
                                VoiceState.REVIEWED -> "本轮已点评"
                                VoiceState.ERROR -> "语音未连接"
                                null -> "陪你练英语"
                            }
                        })
                    }
                }
            }
        })
        Toolbar(cornerSize = 24.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action("课程") { studio.stop(); studio.setup = false; studio.shelf = true }
                listOf("盲听", "听写", "精析", "背诵", "转述").forEachIndexed { i, label ->
                    Action(label, studio.lesson != null && !studio.busy) {
                        studio.setup = false
                        studio.move(LearningStage.entries[i])
                    }
                }
            }
        }
    }
}

@Composable
private fun Action(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled) { Text(label) }
}

@Composable
private fun LessonCard(s: Studio) {
    Column(Modifier.width(620.dp).heightIn(max = 540.dp)
        .background(PicoTheme.colorScheme.fillSecondary, RoundedCornerShape(32.dp))
        .verticalScroll(rememberScrollState()).padding(26.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (s.notice.isNotBlank()) Text(s.notice, color = PicoTheme.colorScheme.alert)
        if (s.busy) { Text("正在整理课程…"); return@Column }
        if (s.setup) {
            Text("连接啾啾", style = PicoTheme.typography.headlineMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VoiceProvider.entries.forEach { option ->
                    Action(option.label, option != s.provider) { s.chooseProvider(option) }
                }
            }
            val seed = s.provider == VoiceProvider.SEED
            Text(if (seed) "豆包以语音进行背诵和转述。课文、上轮点评和麦克风音频会发给火山引擎，费用计入你的账号。"
                else "在线练习时，麦克风语音、课文和上轮点评会发给 OpenAI。背诵使用 Realtime，转述使用 GPT-Live 并将转写交给内容核对模型。费用计入你自己的 API 项目。")
            var input by remember(s.provider) { mutableStateOf(s.secret) }
            TextField(value = input, onValueChange = { input = it }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), placeholder = { Text(if (seed) "火山引擎豆包语音 API Key" else if (s.drill == Drill.RETELL) "支持 Live 和 Responses 的个人 API 密钥" else "Realtime API 凭据") })
            Action("连接并开始", input.isNotBlank()) {
                s.secret = input.trim(); s.setup = false; s.startCoach()
            }
            Action("返回") { s.setup = false }
            if (s.secret.isNotEmpty()) Action("清除本次凭据") { s.secret = ""; input = ""; s.setup = false }
            return@Column
        }
        if (s.shelf || s.lesson == null) {
            Text("我的课程", style = PicoTheme.typography.headlineMedium)
            s.courses.forEach { c -> Action(c.lesson.title) { s.select(c) } }
            Action("导入 .tootpack 课程包") { s.pick?.invoke() }
            return@Column
        }
        val lesson = s.lesson ?: return@Column
        val sentence = s.sentence ?: return@Column
        Text(lesson.title, style = PicoTheme.typography.headlineMedium)
        key(lesson.id, s.stage, s.line) {
            when (s.stage) {
                LearningStage.IMMERSION -> {
                    Text(lesson.guidingQuestion ?: "先听一遍，留意发生了什么。")
                    Action(if (s.playing) "停止" else "听完整篇") { s.listen(false) }
                }
                LearningStage.DICTATION, LearningStage.ANALYSIS -> {
                    Text("句子 ${s.line + 1} / ${s.sentences.size}")
                    if (s.stage == LearningStage.DICTATION) {
                        var draft by remember { mutableStateOf("") }
                        var checked by remember { mutableStateOf(false) }
                        TextField(value = draft, onValueChange = { draft = it; checked = false },
                            placeholder = { Text("写下听到的英文") })
                        Action("核对", draft.isNotBlank()) { checked = true }
                        if (checked) {
                            val result = DictationDiffEngine.evaluate(sentence.text, draft)
                            Text(sentence.text)
                            Text("逐词匹配 ${(result.accuracy * 100).toInt()}%")
                            if (result.missedWeakWords.isNotEmpty()) Text("留意弱读 · " + result.missedWeakWords.joinToString())
                        }
                    } else {
                        Text(sentence.text, style = PicoTheme.typography.titleLarge)
                        sentence.notes?.let { n ->
                            listOf(n.translation, n.structure).plus(n.points).plus(n.speech)
                                .filter { it.isNotBlank() }.forEach { Text(it) }
                        } ?: Text(sentence.grammarNote ?: "听原音，留意重音与意群。")
                        lesson.collocations.filter { it.sentenceID == sentence.id }.forEach { Text("${it.phrase} · ${it.meaning}") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Action("上一句", s.line > 0) { s.seek(s.line - 1) }
                        Action(if (s.playing) "停止" else "听这句") { s.listen(true) }
                        Action("下一句", s.line < s.sentences.lastIndex) { s.seek(s.line + 1) }
                    }
                }
                else -> PracticeCard(s)
            }
        }
    }
}

@Composable
private fun PracticeCard(s: Studio) {
    Text("${s.drill.label} · 第 ${s.roundNumber} 轮", style = PicoTheme.typography.titleLarge)
    Text("语音服务 · ${s.provider.label}")
    Text(s.round.visibleCue(s.lesson?.retellingAnchors.orEmpty()))
    if (s.drill == Drill.RETELL && s.learnerCaption.isNotBlank()) Text("你 · " + s.learnerCaption)
    if (s.caption.isNotBlank()) Text(s.caption)
    if (s.prior.isNotBlank() && s.voice == null) {
        var expanded by remember { mutableStateOf(false) }
        Action(if (expanded) "收起点评" else "回看上轮点评") { expanded = !expanded }
        if (expanded) Text(s.prior)
    }
    if (s.active) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.provider == VoiceProvider.OPENAI) Action("我说完了", s.voice == VoiceState.LISTENING || (s.drill == Drill.RETELL && s.voice == VoiceState.SPEAKING)) { s.finish() }
            Action("结束会话") { s.stop() }
        }
    } else if (s.voice == VoiceState.REVIEWED) {
        Action("进入下一轮") { s.next() }
    } else {
        Action("和啾啾练习", !s.recording) { s.startCoach() }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action(if (s.recording) "保存录音" else "本机自练") { s.record() }
            if (!s.recording) Action(if (s.playing) "停止播放" else "对照原音") { s.listen(false) }
            if (s.hasRecording && !s.recording) {
                Action(if (s.playing) "停止" else "听我的录音") { s.listen(false, own = true) }
                Action("下一轮") { s.next() }
            }
        }
    }
    if (!s.active) Action("切换语音服务或凭据", !s.recording) { s.stop(); s.setup = true }
}
