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

`adb shell input` と `adb emu event` のキーは、サービスの `onKeyEvent()` に届かない。
`adb shell uinput` で仮想のゲームパッドを作ると、ボタンもレバーも実物と同じ経路で届く。

```
adb shell uinput - < pad.json
```

`pad.json` には、登録と入力を 1 行ずつ書く。次は `BUTTON_A` を 80ms 押す例。

```
{"id":1,"command":"register","name":"Test Pad","vid":121,"pid":6,"bus":"usb","configuration":[{"type":100,"data":[1]},{"type":101,"data":[304,305,307,308]}]}
{"id":1,"command":"delay","duration":2500}
{"id":1,"command":"inject","events":[1,304,1,0,0,0]}
{"id":1,"command":"delay","duration":80}
{"id":1,"command":"inject","events":[1,304,0,0,0,0]}
{"id":1,"command":"delay","duration":1000}
```

届いたタッチは、全画面の View で `ACTION_DOWN`・`ACTION_UP`・`ACTION_CANCEL` を記録するアプリを前面に出して確かめる。

APK を入れた直後にユーザー補助を有効にすると、設定が消えることがある。数秒待ってから有効にする。

新しい AVD では、ユーザー補助を有効にする前に次を実行する。

```
adb shell appops set com.slotpad ACCESS_RESTRICTED_SETTINGS allow
```
