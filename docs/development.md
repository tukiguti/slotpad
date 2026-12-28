# 開発環境と動作確認

## 環境

| 項目 | 版 |
|---|---|
| Android Gradle Plugin | 8.5.2 |
| Gradle | 9.3.0（wrapper） |
| Kotlin | 1.9.24 |
| compileSdk / targetSdk | 35 |
| minSdk | 30 |

2026-12-29 に、Android Studio 同梱の JDK 25 で `./gradlew assembleDebug` が通ることを確認した。
`local.properties` は端末ごとの設定なので git に入れない。`ANDROID_HOME` を設定するか、Android Studio で開いて作る。

自動テストは無い。リリース用の署名も設定していない。

## 実機での確認

1. 入力モニタに全ボタンとレバーが出るか
2. 普通のアプリで、意図した位置がタップされるか
3. 対象アプリで、単発・スライド打ち・ほぼ同時押し・長押しが届くか

`adb install -r` の後は、ユーザー補助を OFF → ON しないとサービスが動かないことがある。

デバッグ版の署名鍵はパソコンごとに違う。別のパソコンで作った APK は上書きできず、アンインストールが必要になる。アンインストールするとボタンと座標の設定は消える。

## エミュレータでの確認

`adb shell input` と `adb emu event` のキーは、サービスの `onKeyEvent()` に届かない。以前の検証では次の方法を使った。

- 一時的なブロードキャストの受け口を作り、`KeyEvent` と `MotionEvent` をサービスに直接渡す
- 開発者オプションの「ポインタの位置」で、指の上げ下げを見る
- `TYPE_ACCESSIBILITY_OVERLAY` の全画面 View を置き、`ACTION_DOWN`・`ACTION_UP`・`ACTION_CANCEL` の時刻を記録する

これらの検証用コードはリポジトリに残っていない。

新しい AVD では、ユーザー補助を有効にする前に次を実行する。

```
adb shell appops set com.slotpad ACCESS_RESTRICTED_SETTINGS allow
```
