package app.interpreter

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicNone
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.CircleShape
import android.content.Intent
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material3.AssistChip
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 起動時に新しい版があるか確かめる（あればホームの上に出る）
        Thread { Updater.check() }.start()
        setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    var settings by remember { mutableStateOf(false) }
                    var history by remember { mutableStateOf(false) }
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        when {
                            settings -> {
                                BackHandler { settings = false }
                                SettingsScreen(onBack = { settings = false })
                            }
                            history -> {
                                BackHandler { history = false }
                                HistoryScreen(onBack = { history = false })
                            }
                            else -> BigText {
                                MainScreen(
                                    onSettings = {
                                        // 設定でマイクを試せるよう、聞くのは止める
                                        Talk.cancelListening()
                                        settings = true
                                    },
                                    onHistory = {
                                        Talk.cancelListening()
                                        history = true
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // 画面を離れたら聞くのをやめる（マイクを開けたままにしない）
        Talk.cancelListening()
    }
}

/** 吹き出しと 🎤 の色（設定で、自分と相手それぞれ選ぶ）。明るい画面用と暗い画面用 */
enum class Hue(val label: String, val button: Long, val bubble: Long, val darkButton: Long, val darkBubble: Long) {
    BLUE("青", 0xFF2E6E8E, 0xFFD6EAF4, 0xFF8CCDEB, 0xFF1E4658),
    ORANGE("橙", 0xFFA85A1E, 0xFFF8E3D2, 0xFFF2B98A, 0xFF5A3618),
    GREEN("緑", 0xFF2E7D4F, 0xFFD8F0E0, 0xFF8FD8A8, 0xFF1E4A30),
    PURPLE("紫", 0xFF6A4C9C, 0xFFE8DEF8, 0xFFD0BCFF, 0xFF3E2E5E),
    PINK("桃", 0xFFA03E6A, 0xFFFADCE8, 0xFFFFB0CF, 0xFF5E2440),
    RED("赤", 0xFFA33A3A, 0xFFF8DADA, 0xFFFFB3AE, 0xFF5C2222),
    YELLOW("黄", 0xFF8A6D00, 0xFFFFF1C2, 0xFFF2D16B, 0xFF4A3C00),
    GRAY("灰", 0xFF505A64, 0xFFE2E6EA, 0xFFC0C8D0, 0xFF3A4048);

    companion object {
        fun of(name: String, def: Hue) = entries.firstOrNull { it.name == name } ?: def
        /** いまの色（自分, 相手）。変えたらすぐ画面に出る */
        val current = kotlinx.coroutines.flow.MutableStateFlow(BLUE to ORANGE)
    }
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = if (dark) {
        darkColorScheme(primary = Color(0xFF8CCDEB), secondary = Color(0xFFB5C9D4))
    } else {
        lightColorScheme(primary = Color(0xFF2E6E8E), secondary = Color(0xFF4F6370))
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

/** 会話の画面だけ文字を大きく（端末の文字の大きさの設定に、選んだ倍率をかける）。設定の画面はそのまま */
@Composable
fun BigText(content: @Composable () -> Unit) {
    val d = LocalDensity.current
    // 大きさは設定「表示」で選ぶ（ふつう 1.0・大きい 1.2・とても大きい 1.4）
    val scale = Settings(LocalContext.current).textScale
    CompositionLocalProvider(LocalDensity provides Density(d.density, d.fontScale * scale), content = content)
}

/** 自分と相手の色（🎤 と吹き出しでそろえる）。設定で選んだ色（はじめは自分＝青、相手＝橙） */
data class SideColors(val button: Color, val onButton: Color, val bubble: Color, val onBubble: Color)

@Composable
fun sideColors(mine: Boolean): SideColors {
    val dark = isSystemInDarkTheme()
    val pair by Hue.current.collectAsState()
    val h = if (mine) pair.first else pair.second
    return if (dark) {
        SideColors(Color(h.darkButton), Color(0xFF101418), Color(h.darkBubble), Color(0xFFF2F4F6))
    } else {
        SideColors(Color(h.button), Color.White, Color(h.bubble), Color(0xFF1A1C1E))
    }
}

private fun copy(ctx: Context, text: String) {
    val cm = ctx.getSystemService(ClipboardManager::class.java) ?: return
    cm.setPrimaryClip(ClipData.newPlainText("text", text))
}

// ─────────────────────────────── 会話の画面 ───────────────────────────────

/** 消したあとに出す「元に戻す」 */
private data class Undo(val label: String, val action: () -> Unit)

@Composable
fun MainScreen(onSettings: () -> Unit, onHistory: () -> Unit) {
    val ctx = LocalContext.current
    val st = remember { Settings(ctx) }
    val turns by Store.turns.collectAsState()
    val listening by Talk.listening.collectAsState()
    val auto by Talk.auto.collectAsState()
    val autoWorking by Talk.autoWorking.collectAsState()
    val autoStatus by Talk.autoStatus.collectAsState()
    val live by Talk.live.collectAsState()
    val liveMe by Talk.liveMe.collectAsState()
    val liveThem by Talk.liveThem.collectAsState()
    val level by Talk.level.collectAsState()
    val notice by Talk.notice.collectAsState()
    val suggestions by Talk.suggestions.collectAsState()
    val speaking by Speaker.speaking.collectAsState()

    var partnerCode by remember { mutableStateOf(st.partnerLang) }
    var partnerAuto by remember { mutableStateOf(st.partnerAuto) }
    var showPhrases by remember { mutableStateOf(st.showPhrases) }
    var keysOk by remember { mutableStateOf(Ai.hasAnyKey(st)) }
    val detectedPartner by Talk.detectedPartner.collectAsState()
    // AI の具合（色の点）。5 秒ごとに見直す
    var health by remember { mutableStateOf(Ai.health(ctx, st)) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(5_000)
            health = Ai.health(ctx, st)
        }
    }
    var myCode by remember { mutableStateOf(st.myLang) }
    var autoLangs by remember { mutableStateOf(st.autoLangs) }
    var speakAll by remember { mutableStateOf(st.speakAll) }
    var showInput by remember { mutableStateOf(st.showInput) }
    val me = Langs.of(myCode)
    val them = Langs.of(partnerCode)

    var input by remember { mutableStateOf("") }
    var typedMine by remember { mutableStateOf(true) }
    var editingId by remember { mutableStateOf<Long?>(null) }
    var openId by remember { mutableStateOf<Long?>(null) }
    var undo by remember { mutableStateOf<Undo?>(null) }
    var pendingMic by remember { mutableStateOf<Boolean?>(null) }

    var pendingAuto by remember { mutableStateOf(false) }
    // 画面の形が変わったら描き直す
    var layoutTick by remember { mutableIntStateOf(0) }
    val face = remember(layoutTick) { st.faceToFace }
    val hold = st.holdToTalk
    var bigTurn by remember { mutableStateOf<Turn?>(null) }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val who = pendingMic
        pendingMic = null
        val wantAuto = pendingAuto
        pendingAuto = false
        when {
            !ok -> Talk.notice.value = "マイクを使う許可がないと聞き取れません"
            wantAuto -> Talk.toggleAuto(ctx)
            who != null -> Talk.startListening(ctx, who)
        }
    }
    fun autoMode() {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            Talk.toggleAuto(ctx)
        } else {
            pendingAuto = true
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    fun mic(mine: Boolean) {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            Talk.startListening(ctx, mine, hold)
        } else {
            pendingMic = mine
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    // 会話の画面を出している間は、画面を消さない。画面が消えるとアプリが止まり、全自動で聞くのも止まってしまうため
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = st.keepAwake
        onDispose { view.keepScreenOn = false }
    }

    // 会話の一覧で「新しい会話」にしたら、ここに「元に戻す」を出す
    val justSaved by Store.justSaved.collectAsState()
    LaunchedEffect(justSaved) {
        val saved = justSaved ?: return@LaunchedEffect
        undo = Undo("いまの会話を一覧に残して、新しい会話にしました") { Store.open(saved) }
        Store.justSaved.value = null
    }

    // 「元に戻す」はしばらくしたら消す
    LaunchedEffect(undo) {
        if (undo != null) {
            delay(8_000)
            undo = null
        }
    }

    val listState = rememberLazyListState()
    // 新しい発言が来たら、いちばん下（新しいほう）を見せる
    LaunchedEffect(turns.size) { if (turns.isNotEmpty()) listState.animateScrollToItem(0) }

    // 画面は相手も見るので、ふたりで見るところは英語。
    // 自分だけが触るところ（片づけ・知らせ・入力の切り替えなど）は自分の言語（日本語）。
    // ボタンは押しやすいよう下にまとめる。

    // 聞いているようすのアイコン
    val statusIcon: @Composable () -> Unit = {
        val outline = MaterialTheme.colorScheme.outline
        val active = MaterialTheme.colorScheme.primary
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
            when {
                auto && speaking != null && !st.listenWhileSpeaking -> Icon(Icons.AutoMirrored.Filled.VolumeUp, "読み上げ中（休み）", tint = outline)
                auto && autoWorking > 0 -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                auto && autoStatus == "skipped" -> Icon(Icons.Filled.Block, "聞き取れず", tint = outline)
                auto && autoStatus == "hearing" -> Icon(Icons.Filled.GraphicEq, "声を聞いている", tint = active)
                auto -> Icon(Icons.Filled.Hearing, "聞いている", tint = outline)
                listening != null -> Icon(Icons.Filled.GraphicEq, "聞いている", tint = active)
                else -> Icon(Icons.Filled.MicNone, "止まっている", tint = outline)
            }
        }
    }
    val pickThem: (String) -> Unit = { code ->
        partnerCode = code
        st.partnerLang = code
        partnerAuto = false
        st.partnerAuto = false
        autoLangs = st.autoLangs
    }
    // 相手の言語を「おまかせ」に（相手が話した最初の言葉で当てる）
    val pickThemAuto: () -> Unit = {
        partnerAuto = true
        st.partnerAuto = true
    }
    // 「おまかせ」で言語が当たったら、札を切り替える
    LaunchedEffect(detectedPartner) {
        val d = detectedPartner ?: return@LaunchedEffect
        partnerCode = d
        partnerAuto = false
        autoLangs = st.autoLangs
        Talk.detectedPartner.value = null
    }
    // ひとことの並びを開いたとき・相手の言語が変わったとき：まだ訳していないものを前もって訳しておく
    LaunchedEffect(showPhrases, partnerCode) {
        if (showPhrases && keysOk) Talk.preparePhrases(ctx)
    }
    val pickMe: (String) -> Unit = { code ->
        myCode = code
        st.myLang = code
        autoLangs = st.autoLangs
    }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        UpdateBanner()

        // ── 向かい合わせ：上半分は逆さにして相手に向ける ──
        if (face) {
            Box(Modifier.weight(1f).fillMaxWidth().rotate(180f)) {
                PartnerHalf(
                    turns = turns, them = them, listening = listening, auto = auto, partnerAuto = partnerAuto,
                    speakingId = speaking, hold = hold, showPlay = speakAll,
                    onSpeak = { t -> Talk.speak(ctx, t) },
                    onMic = { mic(false) },
                    onRelease = { Talk.stopListening(ctx) },
                )
            }
            // ── まん中：言語ごとに1行。その場の文字と言語の札（どちらも、その人から見て右に札） ──
            HorizontalDivider(thickness = 2.dp, modifier = Modifier.padding(vertical = 2.dp))
            Box(Modifier.fillMaxWidth().rotate(180f)) {
                LiveRow(them, mine = false, text = liveThem, exclude = me.code, icon = statusIcon, onPick = pickThem, auto = partnerAuto, onAuto = pickThemAuto)
            }
            if (listening != null || auto) {
                LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth().height(2.dp))
            }
            LiveRow(me, mine = true, text = liveMe, exclude = them.code, icon = statusIcon, onPick = pickMe)
            HorizontalDivider(thickness = 2.dp, modifier = Modifier.padding(vertical = 2.dp))
        }

        // ── 会話（新しいものが下） ──
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (!keysOk) {
                // はじめての設定：キーが 1 つもないときは、ここで案内する（別の窓は開かない）
                SetupCard(st) { keysOk = true }
            } else if (turns.isEmpty()) {
                Text(
                    "Tap 🎤 and speak.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.align(Alignment.Center).padding(16.dp),
                )
            }
            if (keysOk) LazyColumn(
                state = listState,
                reverseLayout = true,
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item { Spacer(Modifier.height(4.dp)) }
                items(turns.asReversed(), key = { it.id }) { t ->
                    TurnItem(
                        t = t,
                        reader = face,
                        onBig = if (st.bigButton) ({ bigTurn = t }) else null,
                        showSuggest = st.showSuggest,
                        showPlay = speakAll,
                        open = openId == t.id,
                        speaking = speaking == t.id,
                        suggest = suggestions[t.id],
                        onToggle = { openId = if (openId == t.id) null else t.id },
                        onSpeak = { Talk.speak(ctx, t) },
                        onRetry = { Talk.retranslate(ctx, t.id) },
                        onEdit = { editingId = t.id; input = t.source; openId = null },
                        onCopy = { copy(ctx, t.translation.ifBlank { t.source }) },
                        onDelete = {
                            openId = null
                            Store.remove(t.id)?.let { (pos, old) -> undo = Undo("消しました") { Store.undoRemove(pos, old) } }
                        },
                        onSuggest = { Talk.suggest(ctx, t.id) },
                        onCloseSuggest = { Talk.closeSuggestions(t.id) },
                        onUseReply = { r -> Talk.useReply(ctx, t.id, r) },
                        onEditReply = { r -> editingId = null; typedMine = true; input = r.mine },
                    )
                }
            }
        }

        HorizontalDivider(Modifier.padding(vertical = 4.dp))

        // ── 知らせ・元に戻す（自分向け） ──
        if (notice.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(notice, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                IconButton(onClick = { Talk.notice.value = "" }) { Icon(Icons.Filled.Close, "閉じる", Modifier.size(18.dp)) }
            }
        }
        undo?.let { u ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(u.label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { u.action(); undo = null }) { Text("元に戻す") }
            }
        }

        // 聞いている間：声の大きさと、その場の文字（ふたりで見る。向かい合わせでは、まん中の行に出す）
        if (!face && (listening != null || auto)) {
            LinearProgressIndicator(
                progress = { level },
                modifier = Modifier.fillMaxWidth().height(3.dp),
            )
            // ようすはアイコンで、その場の文字は1行で（新しい方を見せる）
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(40.dp)) {
                val outline = MaterialTheme.colorScheme.outline
                val active = MaterialTheme.colorScheme.primary
                statusIcon()
                Spacer(Modifier.width(8.dp))
                Text(
                    live.takeLast(60),
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (!auto) IconButton(onClick = { Talk.cancelListening() }) { Icon(Icons.Filled.Close, "Cancel") }
            }
        }

        // ── 文字で入れる（ふだんは隠す。⌨ で出す。直すときは出る） ──
        if (showInput || editingId != null || input.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
            if (editingId == null) {
                val chip = sideColors(typedMine)
                FilterChip(
                    selected = true,
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = chip.button, selectedLabelColor = chip.onButton, selectedLeadingIconColor = chip.onButton,
                    ),
                    onClick = { typedMine = !typedMine },
                    label = { Text(if (typedMine) "自分" else "相手") },
                    leadingIcon = { Icon(Icons.Filled.SwapHoriz, null, Modifier.size(16.dp)) },
                )
                Spacer(Modifier.width(6.dp))
            }
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                placeholder = {
                    Text(
                        when {
                            editingId != null -> "直す"
                            typedMine -> "${me.name}で入力"
                            else -> "Type in ${them.english}"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                },
                maxLines = 4,
            )
            if (editingId != null || input.isNotEmpty()) {
                IconButton(onClick = { input = ""; editingId = null }) { Icon(Icons.Filled.Close, "Clear") }
            }
            IconButton(enabled = input.isNotBlank(), onClick = {
                val id = editingId
                if (id != null) Talk.edit(ctx, id, input) else Talk.submit(ctx, input, typedMine)
                input = ""
                editingId = null
            }) { Icon(Icons.Filled.Check, "Translate", tint = if (input.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline) }
        }

        // ── よく使うひとこと（💬 で出し入れ。押すと自分の発言として相手の言語で出して読み上げる） ──
        if (showPhrases) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp),
            ) {
                st.phrases.forEach { p ->
                    AssistChip(
                        onClick = { Talk.sayPhrase(ctx, p) },
                        label = { Text(p, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp)) },
                    )
                }
            }
        }

        // ── 言語：それぞれの 🎤 の上に、その言語を出す（押すと選べる。向かい合わせでは、まん中の行に） ──
        if (!face) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
            val toggleAutoLang: (String, Boolean) -> Unit = { code, on -> st.setAutoLang(code, on); autoLangs = st.autoLangs }
            if (auto) {
                // 全自動の間：左右の言語の札はいらないので出さない。止めるボタン（聞く言語つき）と、聞く言語を選ぶ札だけ
                AutoButton(
                    running = true, enabled = true, langs = autoLangs, me = me.code, them = them.code,
                    modifier = Modifier.weight(1f),
                    onToggleLang = toggleAutoLang,
                    compact = true,
                    onClick = { Talk.stopAuto() },
                )
                Spacer(Modifier.width(8.dp))
                AutoLangChip(autoLangs, me.code, them.code, toggleAutoLang)
            } else {
                LangPill(them, mine = false, exclude = me.code, onPick = pickThem, auto = partnerAuto, onAuto = pickThemAuto)
                Spacer(Modifier.weight(1f))
                // まん中：全自動で聞く言語（Auto の上。押すと選べる）
                AutoLangChip(autoLangs, me.code, them.code, toggleAutoLang)
                Spacer(Modifier.weight(1f))
                LangPill(me, mine = true, exclude = them.code, onPick = pickMe)
            }
        }

        // ── マイク：自分（自分の言語）と相手（英語） ──
        if (face || !auto) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
            if (auto) {
                // 全自動：ボタン1つ（押すと止まる。長押しで聞く言語）
                AutoButton(
                    running = true, enabled = true, langs = autoLangs, me = me.code, them = them.code,
                    modifier = Modifier.weight(1f),
                    onToggleLang = { code, on -> st.setAutoLang(code, on); autoLangs = st.autoLangs },
                    onClick = { Talk.stopAuto() },
                )
            } else {
                // 相手は左、自分は右（吹き出しと同じ側）。まん中は全自動
                if (!face) {
                    MicButton(
                        mine = false, label = "Speak", sub = if (hold) "Hold" else if (partnerAuto) "Any language" else them.self, active = listening == false, other = listening == true,
                        modifier = Modifier.weight(1f), hold = hold, onRelease = { Talk.stopListening(ctx) },
                    ) { mic(false) }
                }
                AutoButton(
                    running = false, enabled = listening == null, langs = autoLangs, me = me.code, them = them.code,
                    modifier = Modifier,
                    onToggleLang = { code, on -> st.setAutoLang(code, on); autoLangs = st.autoLangs },
                    onClick = { autoMode() },
                )
                MicButton(
                    mine = true, label = "話す", sub = if (hold) "押したまま" else me.self, active = listening == true, other = listening == false,
                    modifier = Modifier.weight(1f), hold = hold, onRelease = { Talk.stopListening(ctx) },
                ) { mic(true) }
            }
        }

        // ── いちばん下：読み上げ・入力・画面の形・片づけ・設定 ──
        Row(verticalAlignment = Alignment.CenterVertically) {
            // AI の具合：緑＝使える・黄＝残り少ない・赤＝使えない／ネットなし・灰＝キーなし。押すとくわしく
            val dot = when (health.level) {
                0 -> Color(0xFF3FA34D)
                1 -> Color(0xFFE0A800)
                -1 -> MaterialTheme.colorScheme.outline
                else -> Color(0xFFD9534F)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                    health = Ai.health(ctx, st)
                    Talk.notice.value = health.text
                }.padding(end = 6.dp, top = 6.dp, bottom = 6.dp),
            ) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
                Spacer(Modifier.width(4.dp))
                Text("v${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
            }
            Spacer(Modifier.weight(1f))
            run {
                // 自動の読み上げ ON/OFF
                IconButton(onClick = {
                    speakAll = !speakAll
                    st.speakAll = speakAll
                    if (!speakAll) Speaker.stop()
                }, modifier = Modifier.size(44.dp)) {
                    Icon(
                        if (speakAll) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                        if (speakAll) "読み上げ ON" else "読み上げ OFF",
                        tint = if (speakAll) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                    )
                }
                // よく使うひとことを出す・隠す
                IconButton(onClick = { showPhrases = !showPhrases; st.showPhrases = showPhrases }, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Filled.ChatBubbleOutline, "よく使うひとこと", tint = if (showPhrases) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                }
                // 文字の入力欄を出す・隠す
                IconButton(onClick = { showInput = !showInput; st.showInput = showInput }, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Filled.Keyboard, "文字で入れる", tint = if (showInput) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                }
                // ふつう ⇄ 向かい合わせ
                IconButton(onClick = { st.faceToFace = !face; layoutTick++ }, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Filled.ScreenRotation, "向かい合わせ", tint = if (face) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                }
                // 会話の一覧（新しい会話にする・前の会話を開く）
                IconButton(onClick = onHistory, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Filled.History, "会話の一覧")
                }
                IconButton(onClick = onSettings, modifier = Modifier.size(44.dp)) { Icon(Icons.Filled.Settings, "設定") }
            }
        }
    }
    // 大きく見せる（画面いっぱい。押すと閉じる）
    bigTurn?.let { t -> BigView(Store.get(t.id) ?: t) { bigTurn = null } }
    }
}

/** 向かい合わせの上半分（相手用。逆さにして置く）。相手の言語で読めるように出す */
@Composable
private fun PartnerHalf(
    turns: List<Turn>,
    them: Lang,
    listening: Boolean?,
    auto: Boolean,
    partnerAuto: Boolean,
    speakingId: Long?,
    hold: Boolean,
    showPlay: Boolean,
    onSpeak: (Turn) -> Unit,
    onMic: () -> Unit,
    onRelease: () -> Unit,
) {
    val state = rememberLazyListState()
    LaunchedEffect(turns.size) { if (turns.isNotEmpty()) state.animateScrollToItem(0) }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (turns.isEmpty()) {
                Text(
                    "Tap 🎤 and speak.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            LazyColumn(state = state, reverseLayout = true, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Spacer(Modifier.height(4.dp)) }
                items(turns.asReversed(), key = { it.id }) { t ->
                    // 相手から見て、相手の発言は右、自分の発言は左
                    val side = sideColors(t.mine)
                    // 狭いので、相手の言語の文だけ（原文は出さない）
                    val main = if (t.mine) t.translation else t.source
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (t.mine) Alignment.Start else Alignment.End) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = side.bubble, contentColor = side.onBubble),
                            modifier = Modifier.widthIn(max = 360.dp),
                        ) {
                            // 🔊 は吹き出しが寄っている側に（相手から見て、相手の発言は右、こちらの発言は左）
                            val play: @Composable () -> Unit = {
                                if (showPlay && t.translation.isNotBlank()) {
                                    IconButton(onClick = { onSpeak(t) }) {
                                        Icon(
                                            if (speakingId == t.id) Icons.Filled.Stop else Icons.AutoMirrored.Filled.VolumeUp, "Play",
                                            tint = side.onBubble.copy(alpha = 0.7f),
                                        )
                                    }
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
                                if (t.mine) play()
                                Column(Modifier.weight(1f, fill = false).padding(vertical = 8.dp, horizontal = 6.dp)) {
                                    Text(main.ifBlank { "…" }, style = MaterialTheme.typography.titleLarge)
                                }
                                if (!t.mine) play()
                            }
                        }
                    }
                }
            }
        }
        if (auto) {
            Text("Auto: just speak.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(vertical = 8.dp))
        } else {
            MicButton(
                mine = false, label = "Speak", sub = if (hold) "Hold" else if (partnerAuto) "Any language" else them.self,
                active = listening == false, other = listening == true,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp), hold = hold, onRelease = onRelease,
            ) { onMic() }
        }
    }
}

/** 大きく見せる：訳を画面いっぱいに。↻ で上下を逆さに（向かいの人に見せる）。どこかを押すと閉じる */
@Composable
private fun BigView(t: Turn, onClose: () -> Unit) {
    var flipped by remember { mutableStateOf(false) }
    val side = sideColors(t.mine)
    Surface(
        color = side.bubble,
        contentColor = side.onBubble,
        modifier = Modifier.fillMaxSize().clickable { onClose() },
    ) {
        Box(Modifier.fillMaxSize().padding(20.dp)) {
            Column(
                Modifier.align(Alignment.Center).rotate(if (flipped) 180f else 0f),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    t.translation.ifBlank { t.source },
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                if (t.translation.isNotBlank()) {
                    Text(
                        t.source,
                        style = MaterialTheme.typography.bodyLarge,
                        color = side.onBubble.copy(alpha = 0.6f),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                }
            }
            Row(Modifier.align(Alignment.BottomEnd)) {
                IconButton(onClick = { flipped = !flipped }) { Icon(Icons.Filled.ScreenRotation, "上下を逆さに") }
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "閉じる") }
            }
        }
    }
}

/**
 * はじめての設定の案内（キーが 1 つもないとき、会話の場所に出す）。
 * Gemini のキー 1 つで、訳も聞き取りも使える。その場で貼って、✓ で確かめる。
 */
@Composable
private fun SetupCard(st: Settings, onReady: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    var ok by remember { mutableStateOf(false) }
    val url = Settings.SIGNUP["gemini"] ?: ""
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("はじめに：AI のキーを 1 つ入れてください", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(
            "Gemini（Google）のキー 1 つで、訳も聞き取りも使えます。無料で、クレジットカードの登録は要りません。キーはこのスマホの中だけに保存します。",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text("① キーを作る", style = MaterialTheme.typography.labelLarge)
        OutlinedButton(onClick = {
            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }) { Text("キーを作るページを開く") }
        Text("Google にログインして「API キーを作成」を押し、できたキーを写してください。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
        Text("② キーを貼って ✓", style = MaterialTheme.typography.labelLarge)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = key,
                onValueChange = { key = it.trim(); result = "" },
                singleLine = true,
                placeholder = { Text("ここに貼る") },
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.weight(1f),
            )
            if (key.isNotEmpty()) IconButton(onClick = { key = ""; result = "" }) { Icon(Icons.Filled.Close, "消す") }
            IconButton(enabled = key.isNotBlank() && !busy, onClick = {
                st.geminiKey = key
                scope.launch {
                    busy = true
                    result = "確かめています…"
                    val (good, msg) = withContext(Dispatchers.IO) { Ai.quickCheck(ctx, st, "gemini") }
                    ok = good
                    result = msg
                    busy = false
                    if (good) {
                        delay(1_200)
                        onReady()
                    }
                }
            }) {
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else Icon(Icons.Filled.Check, "保存して確かめる", tint = if (key.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
            }
        }
        if (result.isNotEmpty()) {
            Text(result, style = MaterialTheme.typography.bodyMedium, color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
        }
        Text(
            "Groq・Cloudflare など、ほかのキーも入れると、速く・たくさん使えます（⚙ →「最初の設定」）。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline,
        )
    }
}

/** 向かい合わせのまん中の1行：その言語のその場の文字と、言語の札（右はし） */
@Composable
private fun LiveRow(
    lang: Lang, mine: Boolean, text: String, exclude: String, icon: @Composable () -> Unit, onPick: (String) -> Unit,
    auto: Boolean = false, onAuto: (() -> Unit)? = null,
) {
    val c = sideColors(mine)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().height(48.dp).background(c.bubble.copy(alpha = 0.35f)).padding(horizontal = 6.dp),
    ) {
        icon()
        Spacer(Modifier.width(6.dp))
        Text(
            text.takeLast(60),
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        LangPill(lang, mine = mine, exclude = exclude, onPick = onPick, auto = auto, onAuto = onAuto)
    }
}

/** 言語の札（その人の色）。押すと、その場に一覧が出て選べる */
@Composable
private fun LangPill(lang: Lang, mine: Boolean, exclude: String, onPick: (String) -> Unit, auto: Boolean = false, onAuto: (() -> Unit)? = null) {
    var open by remember { mutableStateOf(false) }
    val c = sideColors(mine)
    val shape = RoundedCornerShape(50)
    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(shape)
                .background(c.bubble)
                .border(1.dp, c.button, shape)
                .clickable { open = true }
                .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        ) {
            Text(if (auto) "? Any language" else lang.self, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = c.onBubble)
            Icon(Icons.Filled.ArrowDropDown, "言語を選ぶ", tint = c.onBubble)
        }
        // 高さはほどほどにして、あとは中でスクロール。組ごとに見出し
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 420.dp)) {
            // 相手の言語だけ：「おまかせ」（相手が最初に話した言葉で、AI が言語を当てる）
            if (onAuto != null) {
                DropdownMenuItem(
                    text = {
                        Column {
                            Text("おまかせ（話した言語を当てる）")
                            Text("相手が 🎤 で話すと、言語を当てて切り替えます", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                        }
                    },
                    trailingIcon = { if (auto) Icon(Icons.Filled.Check, null) },
                    onClick = { open = false; onAuto() },
                )
                HorizontalDivider()
            }
            LangGroups(Langs.all.filter { it.code != exclude }) { l ->
                DropdownMenuItem(
                    text = { LangLabel(l) },
                    trailingIcon = { if (!auto && l.code == lang.code) Icon(Icons.Filled.Check, null) },
                    onClick = { open = false; onPick(l.code) },
                    modifier = Modifier.height(44.dp),
                )
            }
        }
    }
}

/** 言語の一覧を組ごとに並べる（見出し付き）。いちばん下に押しやすいよう余白 */
@Composable
private fun LangGroups(langs: List<Lang>, item: @Composable (Lang) -> Unit) {
    langs.groupBy { it.group }.toSortedMap().forEach { (g, list) ->
        Text(
            Langs.GROUPS[g],
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 2.dp),
        )
        list.forEach { item(it) }
    }
    Spacer(Modifier.height(16.dp))
}

/** 一覧の1行：日本語の名前と、その言語での名前（小さく） */
@Composable
private fun LangLabel(l: Lang) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(l.name, maxLines = 1)
        if (l.self != l.name) {
            Text("  ${l.self}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline, maxLines = 1)
        }
    }
}

/** 全自動で聞く言語の一覧（その場に出す。選んでも閉じない） */
@Composable
private fun AutoLangMenu(open: Boolean, onDismiss: () -> Unit, langs: List<String>, me: String, them: String, onToggleLang: (String, Boolean) -> Unit) {
    DropdownMenu(expanded = open, onDismissRequest = onDismiss, modifier = Modifier.heightIn(max = 420.dp)) {
        Text(
            "全自動で聞く言語",
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
        LangGroups(Langs.all) { l ->
            val fixed = l.code == me || l.code == them
            val on = l.code in langs
            DropdownMenuItem(
                text = { LangLabel(l) },
                enabled = !fixed,
                leadingIcon = { Checkbox(checked = on || fixed, onCheckedChange = null, enabled = !fixed) },
                // 選んでも閉じない（続けて選べる）
                onClick = { onToggleLang(l.code, !on) },
                modifier = Modifier.height(44.dp),
            )
        }
    }
}

/** 全自動で聞く言語の札（JA EN ▾）。押すと一覧 */
@Composable
private fun AutoLangChip(langs: List<String>, me: String, them: String, onToggleLang: (String, Boolean) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)
    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(shape)
                .border(1.dp, MaterialTheme.colorScheme.outline, shape)
                .clickable { open = true }
                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        ) {
            Text(langs.joinToString(" ") { it.uppercase() }, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, maxLines = 1)
            Icon(Icons.Filled.ArrowDropDown, "全自動で聞く言語を選ぶ", tint = MaterialTheme.colorScheme.primary)
        }
        AutoLangMenu(open, { open = false }, langs, me, them, onToggleLang)
    }
}

/**
 * 全自動のボタン。押すと始める（動いている間は止める）。長押しで、聞く言語の一覧をその場に出して選ぶ。
 * 自分と相手の言語はいつも入るので外せない。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AutoButton(
    running: Boolean,
    enabled: Boolean,
    langs: List<String>,
    me: String,
    them: String,
    modifier: Modifier,
    onToggleLang: (String, Boolean) -> Unit,
    /** 小さく（言語の札の間に収める。1行） */
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    val codes = langs.joinToString(" ") { it.uppercase() }
    val bg = if (running) MaterialTheme.colorScheme.primary else Color.Transparent
    val fg = when {
        running -> MaterialTheme.colorScheme.onPrimary
        enabled -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outline
    }
    Box(modifier) {
        Box(
            Modifier
                .height(if (compact) 40.dp else 76.dp)
                .then(if (running) Modifier.fillMaxWidth() else Modifier.widthIn(min = 72.dp))
                .clip(shape)
                .background(bg)
                .border(1.dp, if (running) bg else MaterialTheme.colorScheme.outline, shape)
                .combinedClickable(enabled = enabled, onClick = onClick, onLongClick = { menu = true })
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (running && compact) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Stop, "全自動を止める", Modifier.size(20.dp), tint = fg)
                    Spacer(Modifier.width(4.dp))
                    Text("Auto", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge, color = fg, maxLines = 1)
                    Spacer(Modifier.width(8.dp))
                    Text(codes, style = MaterialTheme.typography.labelLarge, color = fg, maxLines = 1)
                }
            } else if (running) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Stop, null, Modifier.size(28.dp), tint = fg)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text("Auto", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium, color = fg)
                        Text("$codes　全自動を止める", style = MaterialTheme.typography.labelMedium, color = fg)
                    }
                }
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Auto", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge, color = fg)
                }
            }
        }
        AutoLangMenu(menu, { menu = false }, langs, me, them, onToggleLang)
    }
}

/**
 * 🎤 のボタン。hold なら押している間だけ聞き、離すと onRelease。そうでなければ押すたびに onClick。
 */
@Composable
private fun MicButton(
    mine: Boolean,
    label: String,
    sub: String,
    active: Boolean,
    other: Boolean,
    modifier: Modifier,
    hold: Boolean = false,
    onRelease: () -> Unit = {},
    onClick: () -> Unit,
) {
    val c = sideColors(mine)
    val enabled = !other
    val press by rememberUpdatedState(onClick)
    val release by rememberUpdatedState(onRelease)
    val shape = RoundedCornerShape(16.dp)
    // 聞いている間も色は同じ（演出は控えめ）。印だけ ■ に変わる
    Box(
        modifier
            .height(76.dp)
            .clip(shape)
            .background(if (enabled) c.button else c.button.copy(alpha = 0.35f))
            .pointerInput(hold, enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onPress = {
                        if (hold) {
                            press()
                            tryAwaitRelease()
                            release()
                        }
                    },
                    onTap = { if (!hold) press() },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        // アイコンは左はしにそろえ、文字は残りの場所のまん中に
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
            Icon(if (active) Icons.Filled.Stop else Icons.Filled.Mic, null, Modifier.size(28.dp), tint = c.onButton)
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(label, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium, color = c.onButton, maxLines = 1)
                Text(sub, style = MaterialTheme.typography.labelMedium, color = c.onButton, maxLines = 1)
            }
        }
    }
}

@Composable
/** 訳し戻し（自分の発言だけ。伝わったかの確かめ）を小さく出す */
@Composable
private fun BackLine(t: Turn, side: SideColors) {
    if (!t.mine || t.back.isBlank()) return
    Text(
        "↩ ${t.back}",
        style = MaterialTheme.typography.bodySmall,
        fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
        color = side.onBubble.copy(alpha = 0.6f),
        modifier = Modifier.padding(top = 2.dp),
    )
}

@Composable
private fun TurnItem(
    t: Turn,
    /** 向かい合わせ：自分の言語で読めるように出す（自分の発言は元の文を大きく） */
    reader: Boolean = false,
    /** 大きく見せる（null ならボタンを出さない） */
    onBig: (() -> Unit)? = null,
    /** 💡（返事の案）を出す */
    showSuggest: Boolean = false,
    /** 🔊 を出す（読み上げが ON のときだけ） */
    showPlay: Boolean = true,
    open: Boolean,
    speaking: Boolean,
    suggest: Suggest?,
    onToggle: () -> Unit,
    onSpeak: () -> Unit,
    onRetry: () -> Unit,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    onSuggest: () -> Unit,
    onCloseSuggest: () -> Unit,
    onUseReply: (Reply) -> Unit,
    onEditReply: (Reply) -> Unit,
) {
    val side = sideColors(t.mine)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (t.mine) Alignment.End else Alignment.Start) {
        Card(
            colors = CardDefaults.cardColors(containerColor = side.bubble, contentColor = side.onBubble),
            modifier = Modifier.widthIn(max = 360.dp).clickable { onToggle() },
        ) {
            Column(Modifier.padding(10.dp)) {
                if (reader && t.mine) {
                    // 向かい合わせ：自分の発言は、自分の言語（元の文）だけ。狭いので訳は出さない
                    Text(t.source.ifBlank { "…" }, style = MaterialTheme.typography.titleLarge)
                    BackLine(t, side)
                } else {
                // 向かい合わせでは、相手の発言も訳だけ（原文は出さない）
                if (!reader) Text(
                    t.source.ifBlank { "…" },
                    style = MaterialTheme.typography.bodySmall,
                    color = side.onBubble.copy(alpha = 0.7f),
                )
                when {
                    t.busy -> Column {
                        // 話しながら区切りごとに訳した分（あとで全体を訳し直して整える）
                        if (t.translation.isNotBlank()) {
                            Text(t.translation, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 2.dp))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                            Text("Translating…", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    t.error.isNotEmpty() -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t.error.lines().first(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f, fill = false))
                        IconButton(onClick = onRetry) { Icon(Icons.Filled.Refresh, "Retry") }
                    }
                    else -> Column {
                        Text(t.translation, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 2.dp))
                        BackLine(t, side)
                    }
                }
                }
                // ボタンは吹き出しが寄っている側に（自分は右、相手は左）。よく使う 🔊 をいちばん端に
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(0.dp, if (t.mine) Alignment.End else Alignment.Start),
                    modifier = Modifier.align(if (t.mine) Alignment.End else Alignment.Start),
                ) {
                    val buttons = mutableListOf<@Composable () -> Unit>()
                    if (showPlay && t.translation.isNotBlank()) buttons += {
                        IconButton(onClick = onSpeak) {
                            Icon(
                                if (speaking) Icons.Filled.Stop else Icons.AutoMirrored.Filled.VolumeUp, "読み上げ",
                                tint = if (speaking) side.button else side.onBubble.copy(alpha = 0.7f),
                            )
                        }
                    }
                    if (showSuggest && !t.mine && t.translation.isNotBlank()) buttons += {
                        IconButton(onClick = if (suggest == null) onSuggest else onCloseSuggest) {
                            Icon(Icons.Filled.Lightbulb, "返事の案", tint = if (suggest != null) side.button else side.onBubble.copy(alpha = 0.7f))
                        }
                    }
                    if (onBig != null && t.translation.isNotBlank()) buttons += {
                        IconButton(onClick = onBig) { Icon(Icons.Filled.Fullscreen, "大きく見せる", tint = side.onBubble.copy(alpha = 0.7f)) }
                    }
                    if (open) {
                        buttons += { IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, "直す") } }
                        buttons += { IconButton(onClick = onCopy) { Icon(Icons.Filled.ContentCopy, "写す") } }
                        buttons += { IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, "消す") } }
                    }
                    // 自分は右端から、相手は左端から並べる
                    (if (t.mine) buttons.asReversed() else buttons).forEach { it() }
                }
            }
        }
        if (suggest != null) Suggestions(suggest, onRetry = onSuggest, onClose = onCloseSuggest, onUse = onUseReply, onEdit = onEditReply)
    }
}

@Composable
private fun Suggestions(s: Suggest, onRetry: () -> Unit, onClose: () -> Unit, onUse: (Reply) -> Unit, onEdit: (Reply) -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(top = 4.dp, start = 24.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        when (s) {
            Suggest.Loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(6.dp))
                Text("返事の案を考えています…", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "やめる") }
            }
            is Suggest.Failed -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s.message.lines().first(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "閉じる") }
                IconButton(onClick = onRetry) { Icon(Icons.Filled.Refresh, "もう一度") }
            }
            is Suggest.Done -> {
                s.replies.forEach { r ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 10.dp)) {
                            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                                Text(r.style.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                                Text(r.mine, style = MaterialTheme.typography.bodyMedium)
                                Text(r.theirs, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { onEdit(r) }) { Icon(Icons.Filled.Edit, "直してから使う") }
                            IconButton(onClick = { onUse(r) }) { Icon(Icons.Filled.Check, "これで返す", tint = MaterialTheme.colorScheme.primary) }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "閉じる") }
                    IconButton(onClick = onRetry) { Icon(Icons.Filled.Refresh, "ほかの案") }
                }
            }
        }
    }
}
