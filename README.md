# EngineRemoteController

Kotlin / Jetpack ComposeのBluetoothリレー制御アプリと、Cloudflare Workers / D1の遠隔操作画面です。

カメラ監視を追加しました。現地AndroidがLAN内のONVIFカメラから静止画を取得し、閲覧要求がある間だけ非公開R2へ最新の1枚を送信します。新しいPC、Termux、Tunnel、外部サーバーは不要です。

設定・移行・利用量試算・検証結果は [Cloudflareとカメラの設定手順](cloudflare/README.md#カメラ監視の追加設定) を参照してください。

Androidのタブは「接続」「操作」「AI監視」「電圧」「設定」「ログ」の順です。「設定」タブでカメラのIPv4・ONVIFポート・認証情報を入力し、「接続テスト」で保存前の入力を確認できます。保存した設定は通常監視とAI監視で共通です。「AI監視」タブで監視を開始し、稼働状況・推論時間・最新検知を確認したり、検知条件や通知を変更したりできます。

Arduino UNOの接続・校正・履歴の反映は [バッテリー電圧監視](#バッテリー電圧監視) を参照してください。

重要な制限:

- Wansview Q5のGetSnapshotUri対応・認証・画面消灯中の動作は実機未検証です。アプリ設定の「接続テスト」でローカルJPEG取得を確認してください。
- カメラクライアントが接続できるのは、設定したプライベートIPv4のみです。ONVIFが返すURLも同じIPに限定し、URL内の認証情報とHTTPリダイレクトを拒否します。Cloudflare通信はHTTPSです。
- Androidの固定HTTP許可は引き続き `app/src/main/res/xml/network_security_config.xml` で管理されています。APKでHTTPを許可していないIPへ変更した場合、接続テストに「HTTP通信が許可されていません」と表示されます。
- RTSPフォールバックは未実装です。Media1 / GetSnapshotUri非対応時は監視失敗を表示します。
- カメラ監視は既存の遠隔待受サービスが稼働している間に利用できます。再起動後は待受を手動で開始してください。
- 映像は定期更新する静止画です。始動・停止の安全性を映像だけで判断しないでください。

ビルド・テスト:

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
cd cloudflare
npm test
npx wrangler deploy --dry-run
```

本番へのデプロイ、R2作成、本番D1移行は自動実行していません。既存のD1 ID・Secret・操作許可設定を維持して設定してください。

## AI監視（MegaDetector V6）

### 1. PCでモデルを用意する

使用する重みは Microsoft AI for Good の **MDV6-yolov10-c**（[Zenodo v22 / 15398270](https://zenodo.org/records/15398270)）です。[MegaDetector Model Zoo](https://microsoft.github.io/MegaDetector/model_zoo/)の表では、このモデルは **AGPL-3.0** です。ONNX Runtime Android 1.22.0 は [MIT](https://github.com/microsoft/onnxruntime/blob/v1.22.0/LICENSE) です。重みと変換済みモデルはGitの管理対象から外しています。配布用APKにモデルを同梱する場合は、AGPLのライセンス表示・対応ソースの提供条件とAPK全体への適用範囲を確認してください。[AGPL-3.0本文](https://www.gnu.org/licenses/agpl-3.0.html)

Windows / Python 3.11 の例です。変換スクリプトが公式チェックポイントを取得し、固定のSHA-256を検証してからUltralyticsでCPU用FP32モデルを書き出します。検証画像は複数指定できます。

```powershell
python -m venv .ai-work/venv
$aiPython = '.ai-work/venv/Scripts/python.exe'
& $aiPython -m pip install torch==2.6.0 torchvision==0.21.0 --index-url https://download.pytorch.org/whl/cpu
& $aiPython -m pip install ultralytics==8.3.161 onnx==1.17.0 onnxruntime==1.22.0 numpy==1.26.4 opencv-python==4.11.0.86
$env:YOLO_CONFIG_DIR = (Resolve-Path .ai-work).Path
$env:YOLO_AUTOINSTALL = 'false'
Invoke-WebRequest 'https://raw.githubusercontent.com/microsoft/MegaDetector/fd0523ecfb2fa928483748df282d3d5eb294e63f/docs/assets/cat.png' -OutFile .ai-work/cat.png
& $aiPython scripts/export_megadetector.py .ai-work/cat.png
.\gradlew.bat testDebugUnitTest assembleDebug
```

生成先は `app/src/main/assets/MDV6-yolov10-c.onnx`（約9.3 MB）です。APKに非圧縮で同梱し、アプリ起動後にモデルをダウンロードする必要はありません。ONNX RuntimeのCPU実行スレッドは2本、Androidの最小対応はAPI 26です。通常のAPKは `arm64-v8a`、`armeabi-v7a`、`x86_64`、`x86` を含みます。対象端末のABIが決まっていれば、たとえば `.\gradlew.bat -PaiAbi=arm64-v8a assembleDebug` でそのABIだけを含められます。ABIは `adb shell getprop ro.product.cpu.abilist` で確認できます。

| テンソル | 型と固定形状 | 内容 |
| --- | --- | --- |
| `images` | FP32 `[1,3,640,640]` | RGB / NCHW / 0〜1。縦横比を保って線形リサイズ、中央に配置し余白をRGB 114で補完 |
| `output0` | FP32 `[1,300,6]` | 各行は入力画像上の `x1,y1,x2,y2,confidence,classId`。0 = animal、1 = person、2 = vehicle |

YOLOv10のエンドツーエンド出力に追加NMSは不要です。Androidは余白と拡大率を逆変換して入力元画像にクリップし、送信・表示用に左上・右下座標を0〜1に正規化します。変換スクリプトは実画像ごとにPyTorchとONNXのクラス、信頼度（絶対誤差0.002）、座標（2 px以内）を比較します。

### 2. Androidで設定する

1. 現地端末をWansview Q5と同じLANにつなぎ、「設定」タブの「カメラ監視（ONVIF）」でIP・ポート・認証情報を入力します。「接続テスト」で静止画を確認し、カメラ機能をONにして保存します。
2. Androidの「AI監視」タブでAI監視をONにします。モデル名、カメラの状態、認識間隔、推論時間、熱状態と最終検知を確認できます。通知を使う場合はAndroid 13以降で通知を許可します。
3. 初期値はanimalのみ、信頼度0.30、直近3回の有効な推論で2回以上です。対象クラスごとに30秒検出が途切れるとイベントを終了し、前回通知から60秒以内の再通知を抑制します。画像取得や推論に失敗した際は、それまでの確定前の判定材料を破棄します。設定は端末に保存します。モデルが識別する野生動物クラスは `animal` です。
4. Web画面の閲覧リースとは独立して、Androidのフォアグラウンドサービスで動作します。アプリのスイッチかサービス通知の操作でAI監視を停止できます。端末を再起動した場合はアプリを開いて監視状態を確認してください。AI監視の再開でリレー操作は発行されません。

自動モードは3秒から始まり、1、2、3、5、10秒の段階を使います。推論時間のEMA（過去0.8、新規0.2）÷認識間隔が25%を超えると1段階延長、10%未満が30回続くと1段階短縮します。変更後30秒は段階を維持します。省電力モードは最低5秒、手動は1〜10秒です。Androidの省電力モードまたは熱状態MODERATEでは全モードで最低5秒、SEVERE以上は停止して30秒後に再確認します。Android 8〜9では熱状態を「取得非対応」と表示し、推論時間と端末の省電力状態を使用します。失敗時は最大60秒まで再試行間隔を延長します。

### 3. 履歴とオフライン動作

クラウド接続先・端末ID・端末キーが保存済みの場合、確定イベントだけをHTTPSで送信します。インターネット切断中もLANカメラが利用できれば推論を継続します。保存した接続先と端末IDに対して最大40件・6 MiB・7日間の端末内再送キューを使用し、上限超過時は古いイベントから削除します。接続情報が未設定の間は最新検知を端末に記録します。検知画像保存をOFFにすると、それ以降のイベントは検知情報のみ送信します。Webの「AI検知履歴」から認証して履歴と画像を閲覧できます。サーバー設定は [Cloudflareの手順](cloudflare/README.md#ai監視イベント) を参照してください。

Webの検知画像には、保存済みの `bbox` から枠と信頼度を重ねます。animalは黄色、personは青、vehicleは緑です。画面幅に合わせて画像と枠が拡大・縮小し、画像がない場合も検知情報を表示します。

### トラブルシューティングと端末検証

- **モデルを読み込めない**場合は変換ログの形状とクラス、APK内の `assets/MDV6-yolov10-c.onnx`、端末ABIを確認します。モデルが入っていないビルドでも従来機能は利用でき、AI画面に停止理由が表示されます。
- **カメラ取得に失敗**する場合はONVIF接続テスト、LAN接続、HTTP許可IP、カメラとAndroidの時刻を確認します。**再送待ち**が続く場合は端末の時刻・端末キー、CloudflareのD1マイグレーションとR2バインディングを確認します。
- **推論が遅い・停止する**場合はAI画面で推論時間、熱状態、省電力状態を確認します。実機評価では `adb shell dumpsys meminfo dev.aw.engineremotecontroller` で監視前と監視中のPSS、`adb shell dumpsys thermalservice` で熱状態を記録し、画面消灯・復帰、カメラ切断・復旧、ネット切断・再送、Web同時閲覧時の更新とBluetooth応答を確認してください。
- 公式画像をカメラと同じJPEG形式に変換した検証画像で、Androidの推論時間とプロセスPSSを記録できます。下の `mdv6-cat.jpg` は検証用APKにだけ含まれます。

```powershell
New-Item -ItemType Directory -Force app/src/androidTest/assets | Out-Null
& $aiPython -c "import cv2; cv2.imwrite('app/src/androidTest/assets/mdv6-cat.jpg', cv2.imread('.ai-work/cat.png'), [cv2.IMWRITE_JPEG_QUALITY, 95])"
.\gradlew.bat connectedDebugAndroidTest
adb logcat -d -s MegaDetectorTest:I
```

模擬ONVIFを使ったバックグラウンド監視テストは、空のAndroidエミュレーターで実行します。デバッグビルド専用のネットワーク設定で `10.0.2.2` だけに追加のHTTP許可を設定し、PCで `python scripts/fake_onvif_camera.py app/src/androidTest/assets/mdv6-cat.jpg` を起動します。`.\gradlew.bat connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.aiCameraHost=10.0.2.2 -Pandroid.testInstrumentationRunnerArguments.aiCameraPort=18765` で画面消灯中の確定検知とOFFを確認できます。

## バッテリー電圧監視

Android 8以降で利用できます。ビルドにはAndroid SDK Platform 35が必要です。USB Hostは任意で、監視・警告の初期設定はOFFです。電圧でリレーやエンジンを自動操作する機能はありません。LiFePO4の残容量は電圧から推定しません。

### 配線とUSB接続

- OSOYOO UNO R3互換機の参考スケッチは [voltage.ino](arduino/voltage/voltage.ino) です。同じ形式を出力している場合、書き換えは不要です。
- 12.8 V 30 Ahのバッテリーのプラス側からR1（10 kΩ）を通してA0へ接続し、A0とGNDの間にR2（2.2 kΩ）を入れます。バッテリーのマイナス側を測定用GNDと共通にします。10 bit ADC、基準5 Vで理論上限は約27.73 Vです。
- **分圧回路だけではセルモーターなどのサージからArduinoを十分保護できません。実運用には電源取り出し部のヒューズと、サージ・過電圧に対応する入力保護回路が必要です。** 理論上限は耐サージ定格ではありません。バッテリー電圧をA0へ直結しないでください。
- データ通信対応のUSBケーブルとOTGアダプターでAndroidをホストとして接続します。端末にOTGスイッチがある場合はONにします。OTGと常時充電を同時に利用できるかは端末とハブによって異なります。給電方向や長時間運用時の電源も確認してください。
- [usb-serial-for-android 3.12.0](https://github.com/mik3y/usb-serial-for-android/releases/tag/3.12.0) のCDC-ACM、CH340/CH341系ドライバを使用します。115200 bps、8N1、フロー制御なし。ASCIIの `Battery_V:12.801` をLFまたはCRLFで区切ります。UNOで32サンプル平均、約100 ms周期です。Androidは受信専用で、64バイトを超える行を次のLFまで捨てます。

### 操作・復旧・校正

1. 「設定」→「バッテリー監視」で「USB機器を再検索」を押し、機種とポートを選びます。「保存して接続テスト」で監視がONになります。AndroidのUSBアクセスを許可し、UNOのリセット後に「受信中」となることを確認します。監視を止めるにはUSB電圧監視をOFFにして「監視設定を保存」を押します。
2. 拒否した場合は権限を自動要求しません。再検索、機器選択、接続テストで再度許可します。自動再接続は許可済みの同一VID/PIDを対象に1〜30秒のバックオフで行います。同一型番を複数使う場合はポートを選択し直してください。USBアドレスは抜き差しで変化し、VID/PIDだけでは同型機の個体を識別できません。受信が止まったらOTG・給電・ケーブル・スケッチを確認し、接続テストで開き直してください。
3. 安定した状態でテスター測定値を入力し「係数を計算」→「監視設定を保存」。係数はテスター値÷Arduino受信値です。手動入力と1.0へのリセットもできます。Arduinoで分圧計算済みです。Arduino側で校正済みなら二重補正に注意してください。設定保存・接続テストでは監視セッションと集計が再開されます。
4. 「電圧」で直近10秒・60秒（初期値）・300秒を選べます。最大3600点を保持し、5秒統計と累計を独立して表示します。累計リセットは分集計に影響しません。3秒間正常データがなければ現在値は空欄です。通信断を0 Vとして扱いません。
5. 警告は必ずメーカー指定値とBMS仕様を確認してから有効にしてください。初期の入力値は推奨値ではありません。下限未満・上限超過が指定秒数続いた場合だけ警告し、下限＋ヒステリシス以上、上限−ヒステリシス以下でそれぞれ解除します。通信断は別の警告です。通知音は60秒間隔に制限します。Android 13以降では通知を許可してください。
6. 画面消灯中も継続するには既存の遠隔待受を開始してください。監視はRelayServiceが所有し、画面からのバインドと遠隔待受の両方が終了すると解放されます。端末再起動後は遠隔待受を手動で開始してください。

### Web履歴と手動反映

既存の遠隔待受中、5秒間隔の `/api/device/poll` に任意の `battery` を同梱します。旧Workerは追加フィールドを無視し、旧Androidからの送信時は測定情報なしになります。端末時刻を自動設定にしてください。Webは `/api/status` により最終測定時刻と直近5秒の統計を表示し、更新が10秒以上途絶えた値を現在値に使いません。非表示タブでは定期取得を休止します。

AndroidでUTCの分境界ごとに全有効値の最小・最大・平均・末尾・件数を集計します。次のpollで直近の完了分を送り、端末IDと分の組で重複を除外します。起動直後と切断を含む分は実測分だけです。長期再送キューはありません。通信停止・アプリ終了・設定変更・非同期保存失敗による欠測は補間しません。D1には最新状態を上書きし、履歴は毎分最大1行です。既存の15分Cronで30日を過ぎた履歴を100行ずつ削除します。

「電圧履歴」を開いた間だけ、操作セッション認証付きの `/api/battery/history?hours=1` を取得します。1・6・24・168・720時間の5種類、最大720点です。長期間は区間内の最低・最高とサンプル数による加重平均を返します。区間内の一部欠測は空白として区別できません。

既存環境では以下を **管理者が本番反映時のみ** 実行してください。対象アカウント、D1 ID、R2、Secret、許可操作を既存のまま確認し、マイグレーションを先に適用します。0004_battery.sqlは電圧専用のテーブルと索引だけを追加します。

```powershell
cd cloudflare
npm ci
npm run db:remote
npm run deploy
```

ローカル確認は `npm test`、`npm run db:local`、`npx wrangler deploy --dry-run` を実行します。既存のローカル専用 .dev.vars を用意し、`npm run dev` を起動した状態で別の端末から `npm run test:smoke` を実行します。

### 実機確認チェックリスト

- CDC-ACMとCH340/CH341で許可、拒否、再許可、複数機器の選択、抜き差し、UNOリセット、3秒の受信停止、監視OFF後のポート解放を確認します。
- テスターと校正前後を比較し、約10 Hz、短時間の降下、継続時の警告と解除、通知抑制、分集計の最低値を確認します。警告試験には安全な模擬入力を使います。
- 画面消灯中の連続受信、充電・発熱・メモリ、Bluetooth時間指定OFF・緊急全OFFの応答、カメラ・AI同時監視を安全な試験負荷で確認します。
- PCとスマートフォンでWebの5期間、欠測、通信復旧、タブ非表示時の通信停止を確認します。
