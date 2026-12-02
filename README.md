# たぺいの通訳

自分（日本語）と相手（英語など）の会話を手伝う、自分用の Android アプリです。

- 🎤「話す」（自分・右）「Speak」（相手・左）のボタンで話すと、話しながら区切りごとに訳していき、話し終わると聞き直して全体を整え、読み上げます。
- まん中の「Auto」で全自動：ボタンを押さなくても、ふたりの会話を拾って、言語で話し手を見分けて訳していきます（ネットと Groq のキーが要ります）。
- 文字で入れることもできます（✓ で訳す）。
- 相手の言葉の 💡 を押すと、返事の案を出します（短く／ていねい／質問で返す。設定で ON/OFF）。案の ✓ でそのまま相手の言葉で読み上げます。
- 相手の言語は、画面の上の「日本語 ⇄ 英語」から変えられます（中国語・韓国語なども選べます）。
- 会話は端末の中に保存します。片づけた会話はゴミ箱に 30 日残り、戻せます。

## 入れ方

1. [Releases](https://github.com/tapeinooo/interpreter/releases) の最新の `interpreter-v1.0.xx.apk` をスマホで開いて入れます。
2. 設定（⚙）→「最初の設定」で AI のキーを入れ、「つながるか確かめる」を押します。
3. 同じ所の「日本語を準備」「英語を準備」で、ネットがなくても聞き取れるようにしておくと安心です。

## AI のキーを作るページ

キーはアプリの設定 →「最初の設定」に入れます（その下の「キーを作る」を押しても開けます）。

| サービス | 使いどころ | キーを作るページ |
|---|---|---|
| Groq | 聞き取り・訳 | https://console.groq.com/keys |
| Gemini（Google AI Studio） | 訳・聞き取りの予備 | https://aistudio.google.com/apikey |
| OpenRouter | 訳の予備 | https://openrouter.ai/keys |
| Cloudflare Workers AI | 聞き取り・訳の予備 | https://dash.cloudflare.com/profile/api-tokens （アカウント ID はダッシュボードに出る） |
| Cerebras | 訳 | https://cloud.cerebras.ai/ |
| Mistral | 訳・聞き取り | https://console.mistral.ai/api-keys |
| SambaNova | 訳・聞き取り | https://cloud.sambanova.ai/apis |
| GitHub Models | 訳 | https://github.com/settings/personal-access-tokens （Models を読む権限のトークン） |
| NVIDIA | 訳 | https://build.nvidia.com/ |
| Hugging Face | 訳 | https://huggingface.co/settings/tokens |
| Deepgram | 聞き取り | https://console.deepgram.com/signup |

## 更新

起動したときに新しい版があれば、画面の上に出ます。「更新する」を押すと入れ替わります。
設定のいちばん上の「更新を確認」からも確かめられます。

## 通信の使い道

- **Groq**：話し終わったあとの聞き直し（Whisper）と、訳・返事の案。
- **Gemini**：訳（いちばん先に使う）と、聞き取りの予備。
- **OpenRouter**：訳の予備。
- **Cloudflare Workers AI**：聞き取りと訳の予備。
- **そのほか（キーを入れたときだけ）**：Cerebras・Mistral・SambaNova・GitHub Models・NVIDIA・Hugging Face（訳）、SambaNova・Mistral・Deepgram・Gemini（聞き取り）。
- **GitHub**：新しい版があるかの確認と、ダウンロード。

送るのは、話した声（聞き直しをするとき）と、会話の文字だけです。キーは端末の中だけに保存します。
端末内の聞き取りと読み上げは、ネットを使いません（端末によっては Google の仕組みがネットを使うことがあります）。

## 注意

- どれも無料枠の範囲で使う作りです。制限にかかると自動で次の AI に替えます。全部だめなときは、しばらく待つと戻ります。
- 機械の訳なので、大事な話（お金・体のことなど）は確かめながら使ってください。
- Android 13 より前の端末では、その場の文字は出ません（話し終わったあとの聞き直しだけになります）。
