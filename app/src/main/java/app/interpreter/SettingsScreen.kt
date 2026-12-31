package app.interpreter

import android.content.Intent
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.core.content.ContextCompat
import kotlinx.coroutines.isActive
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 「AI モデル」のタブは、くわしい設定を出すときだけ（ふだんは触らなくてよいので隠す） */
private fun tabs(advanced: Boolean) = listOf("よく使う", "表示", "最初の設定") + if (advanced) listOf("AI モデル") else emptyList()

@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var tab by remember { mutableIntStateOf(0) }
    var advanced by remember { mutableStateOf(Settings(ctx).showAdvanced) }
    val tabList = tabs(advanced)
    val cur = tab.coerceIn(0, tabList.size - 1)
    var trash by remember { mutableStateOf(false) }
    // ゴミ箱を開いているときの「戻る」は設定へ
    BackHandler(enabled = trash) { trash = false }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (trash) trash = false else onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "戻る") }
            Text(if (trash) "ゴミ箱" else "設定", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            if (!trash) IconButton(onClick = { trash = true }) { Icon(Icons.Filled.Delete, "ゴミ箱") }
        }
        if (trash) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) { TrashTab() }
        } else {
        Column(Modifier.padding(horizontal = 16.dp)) { UpdateSection() }
        TabRow(selectedTabIndex = cur, modifier = Modifier.padding(top = 8.dp)) {
            tabList.forEachIndexed { i, name ->
                Tab(selected = cur == i, onClick = { tab = i }, text = { Text(name, maxLines = 1) })
            }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (tabList[cur]) {
                "よく使う" -> CommonTab()
                "表示" -> DisplayTab()
                "AI モデル" -> ModelsTab()
                else -> SetupTab(advanced) { advanced = it }
            }
        }
        }
    }
}

@Composable
private fun Toggle(label: String, help: String = "", value: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label)
            if (help.isNotEmpty()) Text(help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
        }
        Switch(checked = value, onCheckedChange = onChange)
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp))
}

// ── よく使う（よく変えるものを上に） ──

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CommonTab() {
    val ctx = LocalContext.current
    val st = remember { Settings(ctx) }
    val me = Langs.of(st.myLang)
    val them = Langs.of(st.partnerLang)

    Heading("読み上げ")
    Text("会話の画面の下の 🔊 で、自動の読み上げをまとめて止めたり戻したりできます。", style = MaterialTheme.typography.bodySmall)
    var speakMine by remember { mutableStateOf(st.speakMine) }
    Toggle("自分の言葉を${them.name}で読み上げる", "訳ができたらすぐ", speakMine) { speakMine = it; st.speakMine = it }
    var speakPartner by remember { mutableStateOf(st.speakPartner) }
    Toggle("相手の言葉を${me.name}で読み上げる", "訳ができたらすぐ", speakPartner) { speakPartner = it; st.speakPartner = it }

    HorizontalDivider()
    Heading("訳の確かめ")
    var back by remember { mutableStateOf(st.backCheck) }
    Toggle(
        "訳し戻しを出す",
        "自分の言葉の訳を、もう一度日本語に戻して吹き出しに小さく出します（↩）。意味が変わっていないか確かめられます。訳と一緒に頼むので、AI の回数は増えません",
        back,
    ) { back = it; st.backCheck = it }

    HorizontalDivider()
    Heading("聞き取り")
    var hold by remember { mutableStateOf(st.holdToTalk) }
    Toggle("🎤 は押している間だけ聞く", "押したまま話し、離すと訳します。周りがうるさい所で区切りが安定します", hold) { hold = it; st.holdToTalk = it }
    var autoStop by remember { mutableStateOf(st.autoStop) }
    Toggle("話し終わったら自動で止める", "少し黙ると止まって訳します。OFF なら 🎤 をもう一度押して止めます", autoStop) { autoStop = it; st.autoStop = it }
    var whileSpeaking by remember { mutableStateOf(st.listenWhileSpeaking) }
    Toggle(
        "読み上げ中も聞く",
        "電話と同じエコー消しで、スピーカーの声を消しながら聞きます。拾ってしまった読み上げは捨てます。消え方はスマホによって違います",
        whileSpeaking,
    ) { whileSpeaking = it; st.listenWhileSpeaking = it }
    var relisten by remember { mutableStateOf(st.relisten) }
    Toggle("ネットがあれば聞き直す", "話し終わったあと Whisper（Groq）で聞き直して、より正確にします。Groq の無料枠（1 日 100 回）を使うので、全自動のために OFF にしておくのがおすすめ", relisten) { relisten = it; st.relisten = it }

    HorizontalDivider()
    Heading("全自動（Auto）で聞く言語")
    Text("話されそうな言語を選んでおくと、聞き分けが正確になります。${me.name}と${them.name}はいつも入ります。Auto の長押しでも選べます。", style = MaterialTheme.typography.bodySmall)
    var autoSet by remember { mutableStateOf(st.autoLangs.toSet()) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Langs.all.forEach { l ->
            val fixed = l.code == me.code || l.code == them.code
            FilterChip(
                selected = l.code in autoSet,
                enabled = !fixed,
                onClick = {
                    st.setAutoLang(l.code, l.code !in autoSet)
                    autoSet = st.autoLangs.toSet()
                },
                label = { Text(l.name) },
            )
        }
    }

    HorizontalDivider()
    Heading("よく使うひとこと（💬）")
    Text("会話の画面の下の 💬 で並びを出し、押すと相手の言語で出して読み上げます。1 行に 1 つ、日本語で書きます。一度訳したものは覚えるので、ネットがなくても出せます。", style = MaterialTheme.typography.bodySmall)
    var phrases by remember { mutableStateOf(st.phrasesRaw) }
    OutlinedTextField(phrases, { phrases = it; st.phrasesRaw = it }, modifier = Modifier.fillMaxWidth(), minLines = 4)
    TextButton(onClick = { phrases = Settings.DEFAULT_PHRASES; st.phrasesRaw = phrases }) { Text("はじめの文に戻す") }

    HorizontalDivider()
    Heading("読み上げの声")
    var rate by remember { mutableStateOf(st.speechRate) }
    Text("速さ ${"%.1f".format(rate)} 倍")
    Slider(value = rate, onValueChange = { rate = it }, onValueChangeFinished = { st.speechRate = rate }, valueRange = 0.5f..1.5f, steps = 9)
    var match by remember { mutableStateOf(st.matchVoice) }
    Toggle(
        "話した人の声に合わせる",
        "声の高さで男性か女性かを見分けて、読み上げの声を選びます（目安です）。下で男女の声を選んでいなければ、声の高さを上げ下げして近づけます",
        match,
    ) { match = it; st.matchVoice = it }
    listOf(me, them).forEach { l ->
        Text(l.name, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
        VoicePicker(st, l, "", "ふだんの声")
        if (match) {
            VoicePicker(st, l, "m", "男性の声")
            VoicePicker(st, l, "f", "女性の声")
        }
    }

    HorizontalDivider()
    Heading("マイク")
    MicSettings(st)
    HorizontalDivider()
    Heading("返事の案（💡）")
    var suggestOn by remember { mutableStateOf(st.showSuggest) }
    Toggle("相手の吹き出しに 💡 を出す", "押すと、自分がどう返すかの案を AI が作ります", suggestOn) { suggestOn = it; st.showSuggest = it }
    if (suggestOn) {
        ReplyStyle.entries.forEach { s ->
            var on by remember { mutableStateOf(st.styleOn(s)) }
            Toggle(s.label, value = on) { on = it; st.setStyle(s, it) }
        }
    }
}

// ── 表示（見た目。色はめったに変えないので下に） ──

@Composable
private fun DisplayTab() {
    val ctx = LocalContext.current
    val st = remember { Settings(ctx) }

    Heading("文字の大きさ（会話の画面）")
    var scale by remember { mutableStateOf(st.textScale) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(1.0f to "ふつう", 1.2f to "大きい", 1.4f to "とても大きい").forEach { (v, name) ->
            FilterChip(selected = scale == v, onClick = { scale = v; st.textScale = v }, label = { Text(name) })
        }
    }
    Text("設定の画面の大きさは変わりません。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)

    HorizontalDivider()
    Heading("画面の形")
    var face by remember { mutableStateOf(st.faceToFace) }
    Toggle("向かい合わせ", "上半分を逆さにして相手に向けます。机に置いて向かい合うとき。会話の画面の下の ⟲ でも切り替えられます", face) { face = it; st.faceToFace = it }
    var input by remember { mutableStateOf(st.showInput) }
    Toggle("文字の入力欄を出す", "ふだんは隠しておき、会話の画面の下の ⌨ で出し入れできます", input) { input = it; st.showInput = it }
    var awake by remember { mutableStateOf(st.keepAwake) }
    Toggle("会話の画面では画面を消さない", "画面が消えると聞くのも止まるので、置いたまま全自動で使うときは ON に", awake) { awake = it; st.keepAwake = it }
    var big by remember { mutableStateOf(st.bigButton) }
    Toggle("「大きく見せる」ボタンを出す", "吹き出しの ⛶ で、訳を画面いっぱいに出します", big) { big = it; st.bigButton = it }

    HorizontalDivider()
    Heading("色")
    var myHue by remember { mutableStateOf(st.myHue) }
    var partnerHue by remember { mutableStateOf(st.partnerHue) }
    HuePicker("自分の吹き出しの色", myHue) { myHue = it; st.myHue = it }
    HuePicker("相手の吹き出しの色", partnerHue) { partnerHue = it; st.partnerHue = it }
    // 見本
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        val them = sideColors(false)
        val mine = sideColors(true)
        Card(colors = CardDefaults.cardColors(containerColor = them.bubble, contentColor = them.onBubble), modifier = Modifier.weight(1f)) {
            Text("Hello!", modifier = Modifier.padding(10.dp))
        }
        Card(colors = CardDefaults.cardColors(containerColor = mine.bubble, contentColor = mine.onBubble), modifier = Modifier.weight(1f)) {
            Text("こんにちは！", modifier = Modifier.padding(10.dp))
        }
    }
    if (myHue == partnerHue) Text("自分と相手が同じ色だと、見分けにくくなります", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun VoicePicker(st: Settings, lang: Lang, gender: String, label: String) {
    val key = st.voiceKey(lang.code, gender)
    val voices = remember(lang.code) { Speaker.voices(lang) }
    var current by remember(key) { mutableStateOf(st.voice(key)) }
    var open by remember { mutableStateOf(false) }
    val sample = if (lang.code == "ja") "こんにちは。よろしくお願いします。" else "Hello, nice to meet you."
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        Column {
            TextButton(onClick = { open = true }, enabled = voices.isNotEmpty()) {
                Text(if (voices.isEmpty()) "声がありません" else current.ifEmpty { "おまかせ" }, maxLines = 1)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(text = { Text("おまかせ") }, onClick = { open = false; current = ""; st.setVoice(key, "") })
                voices.forEach { v ->
                    DropdownMenuItem(
                        text = { Text(v.name + if (v.isNetworkConnectionRequired) "（ネット）" else "") },
                        onClick = {
                            open = false
                            current = v.name
                            st.setVoice(key, v.name)
                            // 選んだ声で試しに読む（男女の声は、その高さの人が話したことにして読む）
                            val hz = when (gender) { "m" -> 120f; "f" -> 210f; else -> 0f }
                            Speaker.speak(st, sample, lang, -1, hz)
                        },
                    )
                }
            }
        }
    }
}

/** 吹き出しの色を選ぶ丸の並び */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HuePicker(label: String, value: Hue, onPick: (Hue) -> Unit) {
    val dark = isSystemInDarkTheme()
    Text(label, style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Hue.entries.forEach { h ->
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { onPick(h) }) {
                Box(
                    Modifier.size(36.dp).clip(CircleShape).background(Color(if (dark) h.darkButton else h.button))
                        .border(if (value == h) 3.dp else 0.dp, MaterialTheme.colorScheme.onSurface, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (value == h) Icon(Icons.Filled.Check, null, tint = if (dark) Color.Black else Color.White, modifier = Modifier.size(20.dp))
                }
                Text(h.label, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

/** マイクの取り方・感度と、その場で試す棒 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MicSettings(st: Settings) {
    val ctx = LocalContext.current
    var source by remember { mutableStateOf(st.micSource) }
    var threshold by remember { mutableStateOf(st.micThreshold) }
    var testing by remember { mutableStateOf(false) }
    var level by remember { mutableStateOf(0f) }
    var heard by remember { mutableStateOf(false) }
    var rmsNow by remember { mutableStateOf(0) }
    var msg by remember { mutableStateOf("") }

    Text("マイクの取り方", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        MicSource.available(ctx).forEach { m ->
            FilterChip(
                selected = source == m,
                onClick = { source = m; st.micSource = m },
                label = { Text(m.label) },
            )
        }
    }
    Text(source.help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)

    // 感度：右ほど小さい声も拾う（声とみなす大きさを下げる）
    Text("感度（右ほど小さい声も拾う。上げすぎると物音も拾う）")
    Slider(
        value = 1800f - threshold,
        onValueChange = { threshold = 1800f - it },
        onValueChangeFinished = { st.micThreshold = threshold },
        valueRange = 300f..1650f,
    )

    // 試す：今の取り方で音を聞き、大きさの棒と「声」と分かったかを出す
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { testing = !testing }) { Text(if (testing) "試すのをやめる" else "マイクを試す") }
        if (testing) {
            Text(
                if (heard) "  声として聞こえています" else "  （話してみてください）",
                style = MaterialTheme.typography.bodySmall,
                color = if (heard) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
            )
        }
    }
    if (testing) {
        Box(Modifier.fillMaxWidth().height(14.dp)) {
            LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxSize())
            // 声とみなす大きさの線
            Box(
                Modifier.fillMaxWidth(Mic.meter(threshold.toDouble()).coerceIn(0.01f, 1f))
                    .fillMaxHeight(),
            ) {
                Box(Modifier.align(Alignment.CenterEnd).width(2.dp).fillMaxHeight().background(MaterialTheme.colorScheme.error))
            }
        }
        Text("赤い線より右まで伸びると、声として拾います（🎤 のとき）。全自動では、まわりの音より十分大きければ、線より左でも拾います。いまの大きさ：$rmsNow", style = MaterialTheme.typography.bodySmall)
    }
    if (msg.isNotEmpty()) Text(msg, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)

    LaunchedEffect(testing, source) {
        if (!testing) return@LaunchedEffect
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            msg = "マイクの許可がありません。会話の画面で 🎤 を一度押して許可してください"
            testing = false
            return@LaunchedEffect
        }
        msg = ""
        withContext(Dispatchers.IO) {
            val mic = Mic.open(source, st.listenWhileSpeaking)
            if (mic == null) {
                msg = "マイクを開けませんでした"
                return@withContext
            }
            try {
                mic.record.startRecording()
                val buf = ShortArray(SAMPLE_RATE / 10)
                var lastVoice = 0L
                while (isActive) {
                    val n = mic.record.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    val r = Mic.rms(buf, n)
                    level = Mic.meter(r)
                    rmsNow = r.toInt()
                    if (r > threshold) lastVoice = System.currentTimeMillis()
                    heard = System.currentTimeMillis() - lastVoice < 600
                }
            } finally {
                mic.release()
            }
        }
    }
    // 画面を離れたら止める
    DisposableEffect(Unit) { onDispose { testing = false } }
}

// ── AI モデル ──

@Composable
private fun ModelsTab() {
    val ctx = LocalContext.current
    val st = remember { Settings(ctx) }
    Text(
        "上から順に使います。制限にかかったら次へ。遅いもの（いつも 6 秒以上）は自動で後ろに回します。\n1行に「groq:モデル名」のように書きます（gemini・openrouter・cloudflare）。キーを入れていないものは飛ばします。「gemini:auto-lite」「gemini:auto-flash」「gemini:auto-gemma」は、使える新しいモデルを自動で選びます（auto-lite2 なら 2 番目に新しいもの。Gemini の無料の回数はモデルごとなので、並べるほど多く使えます）。\nGroq の無料枠は、12/14 からモデルごとに 1 日 100 回・1 分 10 回、Whisper の音声は 1 日 2 時間までです。",
        style = MaterialTheme.typography.bodySmall,
    )
    var chat by remember { mutableStateOf(st.chatModels) }
    Heading("訳と返事の案")
    OutlinedTextField(chat, { chat = it; st.chatModels = it }, modifier = Modifier.fillMaxWidth(), minLines = 4)
    Speeds(st.chatModels)
    TextButton(onClick = { chat = Settings.DEFAULT_CHAT; st.chatModels = chat }) { Text("はじめの順に戻す") }

    var stt by remember { mutableStateOf(st.sttModels) }
    Heading("聞き直し")
    Text("「groq:モデル名」「cloudflare」「gemini:auto-lite」", style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(stt, { stt = it; st.sttModels = it }, modifier = Modifier.fillMaxWidth(), minLines = 3)
    Speeds(st.sttModels)
    TextButton(onClick = { stt = Settings.DEFAULT_STT; st.sttModels = stt }) { Text("はじめの順に戻す") }

    OutlinedButton(onClick = { Cooldown.clear() }) { Text("休み中のモデルを使えるように戻す") }
}

@Composable
private fun Speeds(lines: String) {
    val ctx = LocalContext.current
    val st = remember { Settings(ctx) }
    val text = Cand.parse(lines).joinToString("\n") { orig ->
        val c = Ai.shown(ctx, st, orig)
        val ms = Ai.avgMs(ctx, c)
        val rest = Cooldown.remainingMs(c.key)
        val used = Ai.usageText(ctx, st, c)
        "・${orig.key}${if (orig != c) "（${c.model.ifEmpty { "なし" }}）" else ""}：" + (if (ms != null) "%.1f 秒".format(ms / 1000.0) else "まだ使っていない") +
            (if (used.isNotEmpty()) "・$used" else "") +
            (if (rest > 0) "（休み中 あと${rest / 60_000 + 1}分）" else "")
    }
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
}

// ── ゴミ箱（設定の右上のアイコンから開く） ──

@Composable
private fun TrashTab() {
    val trash by Store.trash.collectAsState()
    var confirm by remember { mutableStateOf<Trashed?>(null) }
    val fmt = remember { SimpleDateFormat("M/d HH:mm", Locale.JAPAN) }
    Text("会話の一覧から消した会話は、30 日ここに残ります。↺ で会話の一覧に戻せます。", style = MaterialTheme.typography.bodySmall)
    if (trash.isEmpty()) Text("空です", color = MaterialTheme.colorScheme.outline)
    trash.forEach { c ->
        Card(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp)) {
                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                    Text(c.title.ifBlank { Store.autoTitle(c.turns) } + "・${c.turns.size} 件", style = MaterialTheme.typography.labelMedium)
                    Text(c.turns.firstOrNull()?.source.orEmpty(), maxLines = 1, style = MaterialTheme.typography.bodySmall)
                }
                if (confirm === c) {
                    // 戻せない操作は、その場で一度確かめる
                    Text("完全に消す？", style = MaterialTheme.typography.bodySmall)
                    IconButton(onClick = { confirm = null }) { Icon(Icons.Filled.Close, "やめる") }
                    IconButton(onClick = { Store.deleteForever(c); confirm = null }) { Icon(Icons.Filled.Check, "消す", tint = MaterialTheme.colorScheme.error) }
                } else {
                    IconButton(onClick = { confirm = c }) { Icon(Icons.Filled.Delete, "完全に消す") }
                    IconButton(onClick = { Store.restore(c) }) { Icon(Icons.Filled.Restore, "戻す", tint = MaterialTheme.colorScheme.primary) }
                }
            }
        }
    }
}

// ── 最初の設定 ──

@Composable
private fun KeyField(label: String, initial: String, signup: String? = null, onChange: (String) -> Unit) {
    val ctx = LocalContext.current
    var v by remember { mutableStateOf(initial) }
    var show by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = v,
        onValueChange = { v = it.trim(); onChange(v) },
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = {
            IconButton(onClick = { show = !show }) {
                Icon(if (show) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, "見せる")
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
    // キーを作るページ（押すとブラウザで開く）
    if (signup != null) {
        Text(
            "キーを作る：$signup",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.clickable {
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(signup)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            },
        )
    }
}

@Composable
private fun SetupTab(advanced: Boolean, onAdvanced: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val st = remember { Settings(ctx) }
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    Heading("AI のキー")
    Text("キーはこの端末の中だけに保存します。", style = MaterialTheme.typography.bodySmall)
    Text("まずは Gemini のキー 1 つで、訳も聞き取りも使えます。ほかのキーも入れると、速く・たくさん使えます。", style = MaterialTheme.typography.bodySmall)
    KeyField("Gemini（まずはこれ。訳・聞き取り）", st.geminiKey, Settings.SIGNUP["gemini"]) { st.geminiKey = it }
    KeyField("Groq（いちばん速い。聞き取り・訳）", st.groqKey, Settings.SIGNUP["groq"]) { st.groqKey = it }
    KeyField("Cloudflare のアカウント ID（聞き取り・訳の予備。ダッシュボードの右側に出る番号）", st.cfAccountId) { st.cfAccountId = it }
    KeyField("Cloudflare の API トークン（Workers AI を使える権限）", st.cfToken, Settings.SIGNUP["cloudflare"]) { st.cfToken = it }
    KeyField("OpenRouter（訳の予備）", st.openRouterKey, Settings.SIGNUP["openrouter"]) { st.openRouterKey = it }
    if (Settings.PROVIDER_LABELS.isNotEmpty()) Text("そのほか（どれも無料・クレジットカードなしで使えるもの）", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
    Settings.PROVIDER_LABELS.forEach { (id, label) ->
        val use = "訳"
        KeyField("$label（$use）", st.key(id), Settings.SIGNUP[id]) { st.setKey(id, it) }
    }
    OutlinedButton(enabled = !busy, onClick = {
        scope.launch {
            busy = true
            result = "確かめています…"
            result = withContext(Dispatchers.IO) { Ai.test(ctx, st) }
            busy = false
        }
    }) { Text("つながるか確かめる") }
    Text("それぞれ実際に 1 回だけ頼んで確かめます（訳は短い文、聞き取りは 1 秒の無音。無料の回数を 1〜2 回使います）。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
    if (result.isNotEmpty()) {
        // 結果は選んで写せる。📋 でまとめて写す
        SelectionContainer { Text(result, style = MaterialTheme.typography.bodySmall) }
        TextButton(onClick = {
            ctx.getSystemService(android.content.ClipboardManager::class.java)
                ?.setPrimaryClip(android.content.ClipData.newPlainText("つながるか確かめる", result))
        }) {
            Icon(Icons.Filled.ContentCopy, null, Modifier.size(16.dp))
            Text("  結果を写す")
        }
    }

    HorizontalDivider()
    Heading("端末の中の聞き取り・読み上げ")
    Text("ネットがなくても聞き取れるよう、言語のモデルを入れておきます（Android 13 以上）。", style = MaterialTheme.typography.bodySmall)
    var prep by remember { mutableStateOf("") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(Langs.of(st.myLang), Langs.of(st.partnerLang)).forEach { l ->
            OutlinedButton(onClick = { prep = LocalRecognizer.prepareModel(ctx, l) }) { Text("${l.name}を準備") }
        }
    }
    if (prep.isNotEmpty()) Text(prep, style = MaterialTheme.typography.bodySmall)
    OutlinedButton(onClick = {
        runCatching {
            ctx.startActivity(Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }) { Text("端末の読み上げの設定を開く") }
    Text(
        "読み上げの声が足りないときは、ここで声のデータを入れてください。",
        style = MaterialTheme.typography.bodySmall,
    )

    HorizontalDivider()
    Heading("不具合の記録")
    Text(
        "うまく動かないとき、ここの記録を写して、直す人に貼ってください。どの AI を使ったか・断られた理由・エラーだけを残します（話した文・訳・キーは残しません）。",
        style = MaterialTheme.typography.bodySmall,
    )
    var logCount by remember { mutableIntStateOf(AppLog.count()) }
    var confirmClearLog by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    Text("記録 $logCount 行", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = {
            ctx.getSystemService(android.content.ClipboardManager::class.java)
                ?.setPrimaryClip(android.content.ClipData.newPlainText("不具合の記録", AppLog.report(ctx)))
            copied = true
        }) {
            Icon(Icons.Filled.ContentCopy, null, Modifier.size(16.dp))
            Text(if (copied) "  写しました" else "  記録を写す")
        }
        Spacer(Modifier.weight(1f))
        // 消す前に、その場で一度確かめる（✕ は左、✓ は右端）
        if (confirmClearLog) {
            Text("消す？", style = MaterialTheme.typography.bodySmall)
            IconButton(onClick = { confirmClearLog = false }) { Icon(Icons.Filled.Close, "やめる") }
            IconButton(onClick = { AppLog.clear(); logCount = 0; confirmClearLog = false }) { Icon(Icons.Filled.Check, "消す", tint = MaterialTheme.colorScheme.error) }
        } else {
            TextButton(onClick = { confirmClearLog = true }, enabled = logCount > 0) { Text("記録を消す") }
        }
    }
    // 最近の分だけ、その場で見られる（選んで写せる）
    if (logCount > 0) {
        SelectionContainer {
            Text(AppLog.recent(15).joinToString("\n"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
        }
    }

    HorizontalDivider()
    Toggle(
        "くわしい設定を出す",
        "「AI モデル」のタブ（使う AI の順・今日使った回数）を出します。ふだんは触らなくて大丈夫です",
        advanced,
    ) { st.showAdvanced = it; onAdvanced(it) }
}
