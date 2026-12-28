# SlotPad

ゲームパッドのボタン入力を画面タップに変換する Android アプリ。
アーケードボタンとレバーで作った自作コントローラーで、タッチ操作しか受け付けないパチスロアプリを実機のように打つために作った。

- root も USB デバッグも使わない
- 外部ライブラリに依存しない（Kotlin と標準 SDK だけ）
- 対象は Android 11 以降（minSdk 30）。レバーが軸入力で届く基板では Android 14 以降が必要

## 仕組み

```
アーケードボタン・レバー
     ↓ 2.8mm 平型端子
Zero Delay USB Encoder
     ↓ USB OTG
Android（ゲームパッドとして認識）
     ↓ onKeyEvent() / onMotionEvent()
SlotInputService（AccessibilityService）
     ↓ dispatchGesture()
対象アプリ
```

ユーザー補助サービスは前面のアプリより先にキー入力を受け取れる。受け取ったキーを登録済みの画面座標に変換し、その位置にタップを合成する。

## 主な機能

- 物理ボタンを押すだけのキー登録
- 対象アプリの上にマーカーを重ねる位置指定（1 個ずつ、または全ボタンまとめて）
- 機種ごとの座標を保存するプロファイル
- 単発タップと、押している間タッチし続ける HOLD
- スライド打ちやほぼ同時押しに備えた、タップの順番待ちと時間の調整
- 接続の確認に使う入力モニタ

## ビルドとインストール

Android Studio で開いて Run する。コマンドラインでは次のとおり。

```
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export ANDROID_HOME="$HOME/Library/Android/sdk"
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

adb で入れたあとは、開発者オプションの USB デバッグを OFF に戻す。ON のままだと起動しないアプリがある。

## 文書

| 文書 | 内容 |
|---|---|
| [docs/usage.md](docs/usage.md) | 初期設定と使い方 |
| [docs/troubleshooting.md](docs/troubleshooting.md) | 動かないときの確認 |
| [docs/design.md](docs/design.md) | 設計と、その形にした理由 |
| [docs/development.md](docs/development.md) | 開発環境と動作確認の方法 |
| [docs/history.md](docs/history.md) | 作った経緯と変更の記録 |

## ライセンス

[MIT License](LICENSE)
