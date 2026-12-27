# 技術仕様と状態管理

[READMEに戻る](../README.md)

## 技術構成

Shizuku UserServiceから `android.media.AudioSystem` を読み取り・変更します。

```ini
FOR_SYSTEM = 4
FORCE_NONE = 0
FORCE_SYSTEM_ENFORCED = 11
```

Kotlin / Gradle Kotlin DSL / Compose Material 3 / ViewModel / AIDL / Preferences DataStore。
compileSdk / targetSdk は Android 17（API 37）。AGP 9.4.1 内蔵 Kotlin 2.2.10、
Compose compiler plugin 2.2.10、Gradle Wrapper 9.7.1、JDK 17 を使用します。

```text
app/src/main/
  java/dev/aqua/audiopolicy/
    MainActivity.kt
    AudioPolicyApplication.kt
    ForceUse.kt
    ui/MainScreen.kt
    ui/MainViewModel.kt
    shizuku/ShizukuManager.kt
    shizuku/AudioPolicyUserService.kt
    data/SettingsRepository.kt
    data/OverrideController.kt
    data/AppCatalog.kt
    automation/AudioPolicyEngine.kt
    automation/AutomaticPolicy.kt
    automation/ForegroundGate.kt
    automation/AutomationService.kt
  aidl/dev/aqua/audiopolicy/aidl/IAudioPolicyService.aidl
```

通常アプリは hidden API を直接呼び出しません。UserService 内だけで
`Class.forName("android.media.AudioSystem")` と reflection により
`getForceUse(int)` / `setForceUse(int, int)` を取得・実行します。
`settings put`、`appops`、`service call`、その他の shell command は使用していません。
UserService は通常の Android Service ではなく AIDL Stub です。
`bindUserService()`、`processNameSuffix("audio_policy")`、`daemon(false)`、`version(2)` を使用します。
AIDL の `destroy() = 16777114` は Shizuku の専用トランザクションです。
前面アプリ取得用の `String getForegroundPackage()` も AIDL に追加しています。
Android 10 以上では `ActivityTaskManager.getInstance().getTasks(1)` を使用し、
Android 8/9 では `IActivityManager.getTasks()` の各バージョンのシグネチャに対応します。
これらの hidden API の利用も UserService 内に限定しています。

Application 内の Engine が Manager・状態・排他制御を一元管理し、ViewModel は UI の操作を委譲します。
Activity は保持せず、Activity 再生成時も接続・監視を維持します。画面とサービスで別々の Binder 接続は作りません。
Binder death / disconnect 時は値と接続を無効化します。15 秒の bind タイムアウトと
手動再接続を備え、権限と Binder 生存状態は各呼び出しでも確認します。
Binder 操作は IO スレッド、変更操作は排他制御します。

DataStore に `originalForceUse`、`overrideActive`、`changePending`、`overrideOwner`、`restoreRequested` を保存します。
所有者は MANUAL または AUTOMATIC です。v1.0 の既存復元記録は MANUAL として引き継ぎます。
`automationEnabled`、`targetPackages` に自動設定を保存します。
元の値を永続保存できなければ AudioSystem を変更しません。
成功応答（戻り値 0）と読み戻しの一致を確認した後にのみ `overrideActive` を更新します。
変更途中のプロセス終了や応答喪失に備えた `changePending` は、完了不明の警告を表示します。
復元成功後の読み戻しで一致を確認したときに記録を消去します。
複数回 ON にしても元の 11 を現在の 0 で上書きしません。

## 停止と監視の最適化（v1.2.2）

「復元して停止」を受けた時点で、保存成否に関係なく現在のプロセスの自動適用を停止します。
復元要求の保存に失敗しても、自動OFFの保存を独立して試みます。
OFF保存にも失敗した場合、設定の再通知、画面復帰、再読み込み、再接続で保存済みONに戻しません。
停止の解除は、状態を確認し保存に成功したユーザーの明示的な自動ON操作に限定します。
保存失敗は画面に表示し、復元記録が残れば復元通知を保持します。安全な元の値や未完了記録を保存できない場合は値を推測して書き込みません。
**永続化に失敗した場合、プロセス再生成後まで停止は保証できません。** 再起動時は保存済みの設定を読み込むためです。

実値と記録で確認された手動Override中は、前面アプリを毎周期取得せず、約2秒ごとの音声状態確認を維持します。
手動OFF時は最新の画面・前面状態を確認して、自動所有への引き継ぎか復元を判断します。
観測を省略中は、前面アプリの古い表示を消します。通常の自動監視は250ms周期、退出待ちは0.8秒のままです。

画面OFF中でも、復元情報が残る間は既存の復元処理を継続します。
復元完了と記録解消を確認した後だけ、前面取得と定期的な音声読み取りを休止します。
画面ON・ロック解除の通知で状態を再確認し、監視を再開します。
画面点灯中はロック状態だけで対象外・休止と判定しません。ロック画面上で起動したカメラを含め、通常の250ms周期で前面アプリを確認します。
画面通知は監視開始時に1度登録し、監視終了時に解除します。登録できない環境では周期的な画面確認へ戻します。
手動Overrideは画面OFF・ロックを理由に復元しません。

診断コピーは整合性が必要な音声状態・復元記録・接続状態だけをEngineのロック内で取得し、
診断ファイルの読み込みと履歴取得・文字列生成はロック外で行います。
取得済みの値を不変のスナップショットとして扱い、コピー待ちが復元や手動操作を止めないようにします。
診断の初期OFF、100件上限、非同期記録、プライバシーの仕様は維持しています。

呼び出し削減の測定と検証結果: [停止・監視最適化の検証](../verification/OPTIMIZATION.md)。
電池消費の改善は実測していません。

## エラーからの復帰（v1.2.4）

前面アプリの取得例外は対象外の証拠とせず、1秒・2秒・5秒の間隔で再試行します。成功すれば通常の監視と0.8秒の退出待ちに戻り、復元して停止する指示は再試行より優先します。
4回続けて失敗した場合は自動切替を一時停止し、専用チャネルの固定IDで監視停止を通知します。アプリから再読み込みして再試行できます。通知権限がなくても、エラー表示と復元記録を保持します。
保存失敗、未知の値、不正・未完了記録、書き込み・読み戻し失敗は、この前面取得リトライの対象にしません。停止して確認を求めます。

新しく保存する復元記録には、公開API `Settings.Global.BOOT_COUNT` の取得値も保存します。プロセス内では取得値を使い回します。
記録より起動回数が増え、変更が確定済みで復元要求がなく、実値がOverrideの値0ではなく、保存された元の値と2回一致する場合に限り、古い記録を消去します。音声設定への書き込みは不要です。
取得不能・不正な起動回数、旧版の起動回数なしの記録、同じ起動回数、pendingや明示的な復元待ちは保持します。旧版から引き継いだ不一致の記録には従来どおり明示的な復元が必要です。

自動所有で実値が保存した元の値に戻っている場合、対象アプリが前面なら元の記録を消さずに再適用します。pending保存・戻り値・読み戻し・確定の既存トランザクションを通し、手動所有には適用しません。
外部変更からの再適用は、同一Engineで直近60秒間に3回まで。失敗した試行も数え、再接続では上限をリセットしません。上限到達後は通知して一時停止し、時間経過だけでは再開しません。アプリで状態を確認して再読み込みしてください。
この回数制限はプロセス内のもので、プロセス再生成後にはリセットされます。

自動設定の購読には `distinctUntilChanged()` を適用し、復元用DataStoreの更新だけで同一の自動設定処理を繰り返さないようにしています。
検証の詳細は[復帰処理の検証](../verification/AUTOMATIC_RECOVERY.md)を参照してください。
