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
