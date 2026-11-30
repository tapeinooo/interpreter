# たぺいの通訳

自分（日本語）と相手（英語など）の会話を通訳する Android アプリ。声か文字で入れると訳して表示・読み上げし、💡 で返事の案を出す。

## 共通ルール

このアプリは自分用アプリの共通ルールに従う：
https://github.com/tapeinooo/app-rules/blob/main/RULES.md

作業を始める前に読むこと（読めないときは `add_repo` で `tapeinooo/app-rules` を足すか、
https://raw.githubusercontent.com/tapeinooo/app-rules/main/RULES.md を開く）。
主な点：GitHub Actions でビルド・main への push で自動リリース・版の番号は自動・同じ署名の鍵（Secret に置き、リポジトリに入れない）・アプリの中の更新・
コミットの作者は tapeinooo の noreply・秘密はリポジトリに入れない・利用者への説明は日本語でやさしく。

## このアプリだけの決まり

- 署名の鍵：Secret `RELEASE_KEYSTORE_B64` → `app/release.keystore`。別名・パスワードはどちらも `interpreter`（`app/build.gradle.kts`）。Mac の控えは `~/keys/interpreter-release.keystore`。
- build.yml の例外：Secret がないときも `minifyReleaseWithR8` だけ動かし、コンパイルと縮小が通るかを確かめる（APK は作らない・出さない）。
- 部品の多くは「たぺいノート」（tapeinooo/lecture-notes）から持ってきた：`Engines.kt`（Groq・Gemini・OpenRouter・Cloudflare、制限の待ち時間の読み取り、Cooldown）、`LocalRecognizer.kt`（端末内の聞き取り。最後の文字を待つ `finish` を足した）。
- 言語を足すときは `Langs.kt` の一覧に1行足す。

## ファイルの役割

- `Talk.kt`：流れ。🎤：区切りごとにすぐ訳して書く → 話し終わったら聞き直して全体を訳し直す（修正）→ 読み上げ。全自動：声のかたまりごとに Whisper（言語も当てる）→ 言語で話し手を決める → 訳す → 読み上げ（読み上げ中は聞かない。設定「読み上げ中も聞く」なら電話用マイク＋エコー消しで聞き続け、読み上げた文とほぼ同じ文は捨てる＝`Speaker.isEcho`）。💡 の返事の案
- `Ai.kt`：訳・返事の案・聞き直し。モデルを上から試し、制限なら休ませて次へ、遅いものは後ろへ
- `Listener.kt`：マイク。🎤 は WAV に書きつつ端末内の聞き取りへ渡す（区切りごとに onSegment）。全自動は黙ったら区切って WAV を渡す
- `Speaker.kt`：Android の読み上げ（TextToSpeech）。話した人の声の高さ（`Pitch.kt` で測る）で男女を見分け、設定の男女の声を使う。選んでいなければ高さを上げ下げして近づける
- `Pitch.kt`：声の高さ（自己相関）。165Hz より低ければ男性とみなす（目安）
- `Store.kt`：会話の保存（files/conversation.json）とゴミ箱（30 日）
- `Settings.kt`・`SettingsScreen.kt`：設定（よく使う／AI モデル／ゴミ箱／最初の設定）
- `MainActivity.kt`：会話の画面
- `Updater.kt`・`UpdateUi.kt`：アプリの中の更新（共通ルールのひな形）

## 画面の約束（利用者の好み）

- 話す人の切り替えは 🎤 のボタン2つ（自分・相手）。返事の案は 💡 を押したときだけ作る（無料枠の節約）。
- 自動の読み上げ・返事の案の調子（短く／ていねい／質問で返す）は設定で ON/OFF できる。
- 演出は控えめ（人前で使う）。✓ は右端、✕ はその左。ダイアログを開かない。
- 会話の画面は相手も見るので、ふたりで見る表示は英語。自分だけが触る所（片づけ・知らせ・入力の切り替え・自分の 🎤・返事の案）は自分の言語。設定の画面は日本語。
- ボタンは押しやすいよう画面の下にまとめる（会話は上、新しいものが下）。
- 自分は右・相手は左（🎤 も吹き出しも）。色も自分＝青・相手＝橙でそろえる（`sideColors`）。会話の画面だけ文字を 1.2 倍（`BigText`）。設定の画面はふつうの大きさ。
- 全自動（Auto）は 🎤 2つのまん中。長押しで聞く言語の一覧をその場に出して選べる（設定の「よく使う」でも選べる）。ネットと Groq か Cloudflare のキーが要る（端末内の聞き取りは言語を当てられないため）。聞く言語は設定で選ぶ（自分と相手の言語はいつも入る）。選んでいない言語と当てられたら、ありそうな言語に決めて聞き直す。自分の言葉は、いちばん最近に相手が話した言語に訳す。
