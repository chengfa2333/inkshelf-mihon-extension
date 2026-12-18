# InkShelf Mihon 扩展

把本机或局域网中的 InkShelf 漫画库接入 Mihon。扩展会自动使用 InkShelf 当前的账号登录体系，并通过用户组权限读取漫画。

已推送的 GitHub 仓库：

```text
https://github.com/chengfa2333/inkshelf-mihon-extension
```

GitHub Actions 已成功编译并发布最新 APK：

```text
https://github.com/chengfa2333/inkshelf-mihon-extension/releases/latest
```

## Mihon 扩展仓库（自动更新）

在 Mihon 的 **设置 → 浏览 → 扩展仓库** 中添加下面的地址：

```text
https://raw.githubusercontent.com/chengfa2333/inkshelf-mihon-extension/repo/index.min.json
```

每次 `main` 分支构建成功后，工作流会把最新 APK 和 `index.min.json` 自动发布到公开的 `repo` 分支。该地址会持续指向最新版本。

固定签名证书的 SHA-256 指纹：

```text
e02bef2c6b2f76a3bdcf871acdbc1f575e177cd8f593c333505df432ed9d2698
```

> 如果安装过早期使用临时签名构建的 APK，需要先在 Mihon 中卸载旧扩展，再安装固定签名版本。之后的版本即可直接覆盖升级。

## 功能

- 自定义 InkShelf 地址、用户名和密码。
- 支持正常的首次初始化账号模式，也支持 `APP_PASSWORD` HTTP Basic 兼容模式。
- 支持热门、最近更新、搜索，以及类型、年龄分级和排序筛选。
- 支持系列详情、章节列表、分页图片阅读和 Mihon 下载。
- 社团与作者分开读取：社团显示在 Mihon 的作者栏，作者显示在画师栏。
- 标记为不计流量来源，适合本地局域网。

## 通过 GitHub Actions 编译

1. 在 GitHub 新建一个空仓库，例如 `inkshelf-mihon-extension`。
2. 把本目录的全部文件提交并推送到 `main` 分支。
3. 打开仓库的 **Actions** 页面，等待 `Build InkShelf Mihon Extension` 完成；也可以在页面中手动点击 **Run workflow**。
4. 构建成功后会创建 GitHub Release，并更新 `repo` 分支；进入仓库的 **Releases** 页面下载最新 APK，也可以从 Actions 产物 **InkShelf-Mihon-Extension** 下载。
5. 把 APK 发送到 Android 设备并安装。
6. 完全关闭并重新打开 Mihon。

工作流会拉取 Keiyoushi 当前 Mihon 扩展构建系统，只编译 `:src:zh:inkshelf` 模块。成功构建后会使用固定密钥签名，并把以下内容推送到 `repo` 分支：

```text
repo.json
index.min.json
apk/tachiyomi-zh.inkshelf-v1.6.10.apk
icon/eu.kanade.tachiyomi.extension.zh.inkshelf.png
```

`repo.json` 是新版 Mihon 读取的商店元数据，包含商店名称和固定签名证书指纹；`index.min.json` 保存扩展列表与版本信息。

### 发布新版本

1. 修改扩展代码。
2. 打开 `extension/build.gradle.kts`，把 `versionCode` 从当前数字加一，例如 `9` 改为 `10`。
3. 推送到 `main`（或在 GitHub Actions 页面手动运行 `Build InkShelf Mihon Extension`）。
4. 等待构建成功。工作流会使用相同的固定密钥签名，并更新 Release 与 `repo/index.min.json`。
5. 在 Mihon 的扩展仓库中刷新，即可识别并安装新版本。

`versionCode` 必须递增；否则 Mihon 会认为没有新版本。

### 固定签名配置

仓库的 **Settings → Secrets and variables → Actions** 需要保存：

- `SIGNING_KEY`：PKCS#12 密钥库的 Base64 文本
- `ALIAS`：`inkshelf`
- `KEY_STORE_PASSWORD`：密钥库密码
- `KEY_PASSWORD`：私钥密码

这些 Secret 已配置好。不要删除或重新生成它们，否则新 APK 的签名会变化，已安装用户将无法覆盖升级。GitHub 的 Secret 写入后不能再次读取，请妥善保留密钥备份。

## 在 Mihon 中配置

1. 打开 Mihon，进入 **浏览 → 来源**，找到中文来源里的 **InkShelf**。
2. 点来源右侧的齿轮进入扩展设置。
3. 填写：
   - **InkShelf 服务器地址**：例如 `http://192.168.1.4:14777`
   - **用户名**：InkShelf 账号用户名
   - **密码**：InkShelf 登录密码
4. 返回来源页面并刷新或搜索。

Android 设备上的 `127.0.0.1` 指向手机本身，不能用于连接电脑上的 InkShelf。请填写电脑或 NAS 的局域网 IP，并确认防火墙允许访问 `14777` 端口。

## 注意事项

- 首次使用账号模式时，需要先在浏览器打开 InkShelf 并创建管理员账号。
- 如果 InkShelf 配置了 `APP_PASSWORD`，则填写兼容模式使用的用户名和密码；此时扩展不会使用用户组管理。
- 扩展通过 InkShelf 的 `/api/auth/*`、`/api/series`、`/api/comics/*` 接口工作。
- Mihon 内置下载会把章节页面保存到 Mihon 自己的下载目录；它不会直接保存 InkShelf 原始 CBZ 文件。
- 局域网外访问建议在反向代理上启用 HTTPS，并在扩展中填写 `https://` 地址。
