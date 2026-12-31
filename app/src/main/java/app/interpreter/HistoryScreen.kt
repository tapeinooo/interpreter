package app.interpreter

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 会話の一覧（自分だけが使う画面なので日本語）。
 *  - いちばん上に「新しい会話」：いまの会話を一覧に残して、空の会話にする
 *  - いまの会話：名前を付けられる
 *  - 前の会話：押すと中身が見られる。開く（続きを話す）・写す・名前を変える・消す（ゴミ箱へ。設定の右上から戻せる）
 */
@Composable
fun HistoryScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val turns by Store.turns.collectAsState()
    val history by Store.history.collectAsState()
    val title by Store.title.collectAsState()
    var openId by remember { mutableStateOf<Long?>(null) }
    var renameId by remember { mutableStateOf<Long?>(null) }
    var undo by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var copiedId by remember { mutableStateOf<Long?>(null) }
    val fmt = remember { SimpleDateFormat("M/d HH:mm", Locale.JAPAN) }

    fun copy(text: String) {
        ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("会話", text))
    }

    LaunchedEffect(undo) {
        if (undo != null) {
            delay(8_000)
            undo = null
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "戻る") }
            Text("会話の一覧", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // ── 新しい会話 ──
            item {
                Button(
                    onClick = {
                        // 会話の画面に戻って、そこに「元に戻す」を出す（Store.justSaved）
                        Store.newConversation()
                        Talk.suggestions.value = emptyMap()
                        onBack()
                    },
                    enabled = turns.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.Add, null)
                    Text("  新しい会話にする")
                }
                Text(
                    "いまの会話は、この一覧に残ります（消えません）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            undo?.let { u ->
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(u.first, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { u.second(); undo = null }) { Text("元に戻す") }
                    }
                }
            }

            // ── いまの会話 ──
            item {
                Text("いまの会話", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
                Card(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (turns.isEmpty()) {
                            Text("まだ話していません", color = MaterialTheme.colorScheme.outline)
                        } else {
                            NameField(
                                value = title,
                                hint = Store.autoTitle(turns),
                                onSave = { Store.renameCurrent(it) },
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("${turns.size} 件", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline, modifier = Modifier.weight(1f))
                                IconButton(onClick = {
                                    copy(Store.asText(title.ifBlank { Store.autoTitle(turns) }, turns))
                                    copiedId = -1L
                                }) { Icon(if (copiedId == -1L) Icons.Filled.Check else Icons.Filled.ContentCopy, "写す") }
                            }
                        }
                    }
                }
            }

            // ── 前の会話 ──
            item {
                Text("前の会話", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
                if (history.isEmpty()) {
                    Text("まだありません。「新しい会話にする」と、いまの会話がここに残ります。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                }
            }
            items(history, key = { it.id }) { s ->
                val open = openId == s.id
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        // 名前と日付（押すと中身を見る）
                        Column(Modifier.fillMaxWidth().clickable { openId = if (open) null else s.id }) {
                            if (renameId == s.id) {
                                NameField(value = s.title, hint = Store.autoTitle(s.turns), startEditing = true, onSave = { Store.rename(s, it); renameId = null })
                            } else {
                                Text(Store.titleOf(s), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text(
                                "${fmt.format(Date(s.savedAt))} に残した・${s.turns.size} 件",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.outline,
                            )
                            if (!open) {
                                Text(
                                    s.turns.firstOrNull()?.let { it.translation.ifBlank { it.source } }.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        // 中身（押したときだけ）
                        if (open) {
                            HorizontalDivider(Modifier.padding(vertical = 6.dp))
                            s.turns.forEach { t ->
                                Column(
                                    Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                    horizontalAlignment = if (t.mine) Alignment.End else Alignment.Start,
                                ) {
                                    val side = sideColors(t.mine)
                                    Card(colors = CardDefaults.cardColors(containerColor = side.bubble, contentColor = side.onBubble)) {
                                        Column(Modifier.padding(8.dp)) {
                                            Text(t.source, style = MaterialTheme.typography.bodySmall, color = side.onBubble.copy(alpha = 0.7f))
                                            if (t.translation.isNotBlank()) Text(t.translation, style = MaterialTheme.typography.bodyMedium)
                                        }
                                    }
                                }
                            }
                        }
                        // ボタン（右端に「開く」）
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            IconButton(onClick = {
                                Store.deleteSaved(s)
                                undo = "ゴミ箱に入れました（設定の右上の 🗑 からも戻せます）" to {
                                    Store.trash.value.firstOrNull()?.let { Store.restore(it) }
                                }
                            }) { Icon(Icons.Filled.Delete, "消す（ゴミ箱へ）") }
                            IconButton(onClick = { renameId = s.id }) { Icon(Icons.Filled.Edit, "名前を変える") }
                            IconButton(onClick = { copy(Store.asText(Store.titleOf(s), s.turns)); copiedId = s.id }) {
                                Icon(if (copiedId == s.id) Icons.Filled.Check else Icons.Filled.ContentCopy, "写す")
                            }
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = {
                                Store.open(s)
                                Talk.suggestions.value = emptyMap()
                                onBack()
                            }) {
                                Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("開いて続ける")
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.padding(24.dp)) }
        }
    }
}

/** 名前の欄：その場で書いて ✓ で残す（✕ でやめる） */
@Composable
private fun NameField(value: String, hint: String, startEditing: Boolean = false, onSave: (String) -> Unit) {
    var editing by remember { mutableStateOf(startEditing) }
    var text by remember(value) { mutableStateOf(value) }
    if (!editing) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { editing = true }) {
            Text(value.ifBlank { hint }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Filled.Edit, "名前を付ける", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline)
        }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            singleLine = true,
            placeholder = { Text(hint) },
            label = { Text("名前（例：駅で）") },
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = { text = value; editing = false; if (startEditing) onSave(value) }) { Icon(Icons.Filled.Close, "やめる") }
        IconButton(onClick = { onSave(text.trim()); editing = false }) { Icon(Icons.Filled.Check, "残す", tint = MaterialTheme.colorScheme.primary) }
    }
}
