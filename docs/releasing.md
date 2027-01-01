# 发布与固定签名

从 v2.39 开始使用一份新的固定签名。v2.38 及以前不能覆盖升级到 v2.39，需要卸载后安装（先保存任务信息）；v2.39 之后沿用该密钥即可覆盖升级。密钥不进入 Git 和 Release。

## 一次性设置

1. 安全备份本次交付的 `m3u8tool-v2.39.keystore`，复制为仓库根目录的 `debug.keystore` 可在本地构建。别名 `m3u8tool`，密钥库和密钥密码均为 `android`。
2. 仓库 Settings → Secrets and variables → Actions → New repository secret，名称 `M3U8_KEYSTORE_BASE64`，内容为交付的 `M3U8_KEYSTORE_BASE64.txt` 全部内容（或运行 `base64 -w0 debug.keystore`）。Base64 不是加密，请勿提交或公开。
3. 不要重新生成签名密钥；丢失后无法为已安装应用发布兼容更新。Actions 缺少密钥会停止发布，避免意外换签名。

签名证书 SHA-256：见 `signing-certificate.txt`。它可以公开，用于核对以后版本。

## 打 tag 发布

同步更新 `AndroidManifest.xml` 中的 versionName/versionCode、`test.sh` 版本断言及 README，提交并推送后：

```bash
git tag v2.40  # 示例：必须与 manifest 的 versionName 相符
git push origin v2.40
```

`.github/workflows/release.yml` 会安装 JDK 17 和 Android SDK 33 / Build Tools 34，检查版本、运行纯 Java 单测、构建和验签，随后创建 Release，上传 `M3U8Tool-v版本.apk` 和 SHA256SUMS。混淆映射和证书摘要保留在 Actions artifact 中。版本 tag 应唯一，不要移动已经发布的 tag。

## 本地构建

```bash
export ANDROID_SDK="$ANDROID_HOME"
bash test.sh
```

标准 SDK 布局与原有 on-device SDK 布局均支持，也可设置 `ANDROID_JAR` / `R8_JAR`。密钥路径可用 `M3U8_KEYSTORE` 指定。

## 手动从 main / 其他分支 / 历史 tag 发布新版本

在 [Actions → Manual Release APK](https://github.com/llychao/m3u8-tool/actions/workflows/manual-release.yml) 点击 Run workflow：

- `source_ref`：默认 `main`，也可填写 `refs/heads/feature`、`refs/tags/v2.43` 或无歧义的短名称。
- `release_tag`：留空自动选择下一版本（例如 v2.43 → v2.44）；可手填更高的新版本。
- `version_code`：留空取历史版本、源码及上一正式 APK 的兼容上限后递增；不能低于现有版本。
- `dry_run`：勾选只构建、检查签名并上传 Actions artifact，不创建 tag 或 Release。

工作流验证固定签名证书、上一 APK 包名/签名及版本号，在独立工作区编译，并仅为新版本提交版本元数据（Manifest 和旧的测试版本断言）；推送新 tag，不修改 main 或其他源码分支。先上传草稿 Release 并重新下载校验 APK 与 SHA256，再发布。已存在的 tag 不会被移动。如创建 tag 后发布失败，可检查草稿并使用原有 tag 重试流程，勿强制覆盖已有版本。v2.38 及以前与 v2.39+ 签名不兼容，手动新版本沿用 v2.39+ 当前固定签名。
