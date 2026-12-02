# ShareSave — 安定署名と上書き更新（v1.4.1〜）

## 結論

このリポジトリの `sharesave` アプリは、v1.4.1から**単一の固定リリース鍵**を用いて署名します。これ以降は、同じアプリID (`jp.sharesave.android`)、同じ署名鍵、より大きい `versionCode` を維持することで、上書き更新が可能です。

**以前のv1.4.0、v1.3.4などを直接上書きすることはできません。** これらは実際に異なるデバッグ署名証明書で作成されました。古い秘密鍵がないため、Androidの署名互換性を満たす更新パッケージを作成できません。新しい署名に切り替える最初の1回は、データを退避したうえで古い版を削除する等の移行が必要です。

## 署名鍵の保存とGitHub Secrets

2026年12月2日、利用者が固定署名鍵を未作成・未取得と確認したため、初回の固定署名用鍵を新規作成し、公開証明書指紋を更新しました。固定署名版の初回配布前の変更です。以後はこの鍵・指紋を変更しないでください。秘密鍵とパスワードは利用者が保管し、Secretsへ登録します。

**秘密鍵はGitにコミットしない。** 鍵（.p12）をオフラインで少なくとも2か所へバックアップし、パスワードは別に管理してください。鍵を失うと今後の上書き更新ができなくなり、漏洩すると第三者に正規APKを偽装される恐れがあります。

GitHub `ricesan7/gameplayer` → **Settings → Secrets and variables → Actions → New repository secret** で以下の2つを登録します。

1. `SHARESAVE_KEYSTORE_B64` — 提供した `ShareSave_GitHub_Secret_KEYSTORE_BASE64.txt` の全文（PKCS#12鍵をBase64化したもの）。
2. `SHARESAVE_KEYSTORE_PASSWORD` — 提供した `ShareSave_GitHub_Secret_KEYSTORE_PASSWORD.txt` の全文。

秘密鍵エイリアスは `sharesave` で固定です。GitHub Actionsは実行時だけ鍵を `$RUNNER_TEMP/sharesave-release.p12` に復元し、ジョブ最後に削除します。

**公開証明書の固定SHA-256:**

```
1c7780fff39be64cfce7c04e7a6840f2fce2a6d26c10f2e5d005bced3fbad24c
```

公開ハッシュは `sharesave/signing-cert-sha256.txt` に固定されています。APKの署名指紋が一致しなければワークフローは失敗し、成果物を公開しません。

## APKの生成

Actions → **Build ShareSave Signed APK** → **Run workflow** を実行してください。

- Androidユニットテストが先に実行されます。
- Secrets未設定ならエラーになり、**デバッグ署名APKへのフォールバックはしません**。
- 署名付き `app-release.apk` を作り、`apksigner verify` で署名・証明書指紋を検査します。
- 正常な場合だけ `ShareSave-v1.4.1-stable-signed-release-apk` が成果物として表示されます。

## ローカル署名ビルド

鍵を安全な場所に保存し、環境変数 `SHARESAVE_SIGNING_KEYSTORE` （.p12の絶対パス）と `SHARESAVE_KEYSTORE_PASSWORD` を設定してから、次を実行してください。

```bash
gradle --no-daemon -p sharesave :app:testDebugUnitTest
gradle --no-daemon -p sharesave :app:assembleRelease
```

`assembleDebug` で作成したAPKは公開・配布しないこと。release署名と異なるため、そのAPKは上書き互換性を持ちません。

## 旧APKからの初回移行

1. 今のアプリに必要なブックマーク、閲覧履歴、予約キュー、設定、保存途中の動画を確認します。
2. アプリ専用データはアンインストールすると消去されます。移行前に必要なデータを退避してください。現行バージョンでは簡単なエクスポート機能が未実装です。
3. **署名が一致しない旧デバッグ版には新しい固定署名版を上書きできません。** データの保全方法を確保してから初回移行を実施してください。
4. 固定署名版をインストールした後は、**鍵を変更せず**に `versionCode` を増やして、以後の更新を上書きインストールします。

### セキュリティ

- Secretsや鍵をIssue・プルリク・チャットの公開リンクに貼らないこと。
- 鍵を紛失したときは、署名が同じになる鍵をAPKから復元することはできません。
- 署名が同じでも、実際のダウンロード機能の成功や全端末への互換性は別途実機確認が必要です。
