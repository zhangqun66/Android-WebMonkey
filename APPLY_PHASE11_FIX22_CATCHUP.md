# Phase 11 fix22 补漏包（catch-up）

## 为什么需要这个包

fix20（自动下一集）和 fix21（parsePlay 字符串 header/jx）当时都没单独推，
fix22 的 zip 里又只有 base/spider.py 一个文件。
查了仓库已提交的文件确认：

- base/spider.py：fix22 已在位（def fetch/post 各 1 个）——不用再推。
- SpiderMpvPlayerActivity.java：只有 fix19 的 vo 切换（switchVoForPip×3），
  没有 fix20 的自动下一集（MPV_END_FILE_REASON_EOF×0）。
- SpiderHelper.java：没有 fix21 的 parsePlay（jx 只有 1 处旧引用，
  没有 `native playinfo jx=` 日志）。

所以只补这两个文件，推完仓库就和 fix22 staging 完全一致。

## 内容（2 个文件，仓库相对路径）

- android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderMpvPlayerActivity.java（fix19 vo 切换 + fix20 EOF 自动下一集）
- android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderHelper.java（fix21 parsePlay 字符串 header + jx）

## Push

```
cd Android-WebMonkey
unzip -o webmonkey-phase11-fix22-catchup.zip
git add -A
git commit -m "phase11 fix22 catchup: missing fix20 auto-next + fix21 parsePlay files"
git push
```

## 验收（推完、构建变绿、覆盖安装后）

1. 自动下一集：播完一集自动进下一集；最后一集提示“已经是最后一集”就停。
2. 字符串 header 的播放源：headers 日志不再是空；带 jx 的源打一行 `native playinfo jx=...`。
3. UVod：7 个分类 → 点分类出视频列表 → 点视频详情播放正常。
4. 小窗 vo 切换、全屏、手动切集、比例按钮、换源、后台播放不受影响。
