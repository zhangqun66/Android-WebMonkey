# APPLY — Phase 11 补漏包（catchup）

## 为什么有这个包

Run #54（fix8）绿了，但提交历史里只有 fix8、fix4、fix5、fix2——
fix3、fix6、fix7 三个提交一直没推上去。原因是每个 fix 的 zip
都是增量包（只含当次改动的文件），只推最新一个 zip 会漏掉前面
没推的 fix。

这次 fix8 的两个文件（SpiderSheet、SpiderMpvPlayerActivity）
本身是基于 fix7 做的，所以 fix7 改到这两个文件里的东西
（筛选颜色、小窗 setTitle）已经顺带进去了；但下面 4 个文件
不在 fix8 的包里，仓库里还是旧版，这个包一次补齐。

**注意：不要再去解压旧的 fix7 完整 zip——它会把 fix8 的
SpiderSheet 和 SpiderMpvPlayerActivity 覆盖回旧版。只解这个补漏包。**

## 包含的 4 个文件（全是完整文件，直接覆盖）

| 文件 | 补的是哪次 fix | 内容 |
|---|---|---|
| `WebMonkey/src/main/java/.../spider/SpiderHomeActivity.java` | fix6 + fix7 | fix6 的筛选清列表（clearListOnce）+ fix7 的搜索真 tab（__search__、恢复位、空态提示）+ 筛按钮白边 |
| `WebMonkey/src/main/AndroidManifest.xml` | fix7 | 两个小窗播放页（MPV、老播放页）的 android:label 改成 ""，小窗不再显示“影视” |
| `WebMonkey/src/main/java/.../spider/SpiderPlayerActivity.java` | fix7 | onCreate 加 setTitle("")（和小窗 label 同一套） |
| `WebMonkey/build.gradle` | fix3 + 补漏追加 | Chaquopy pip 加 beautifulsoup4（123TV.py 要 bs4）+ pycryptodome（Crypto 解密）+ cryptography（另一套解密）+ lxml（etree）+ pyquery + ujson + cachetools（按 FongMi/TV 官方 requirements.txt 补齐蜘蛛常用包） |

## 怎么推

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase11-catchup.zip; git add -A; git commit -m "phase11 catchup: fix3 bs4 + fix6 filter fix + fix7 search tab/pip label"; git push
```

## 验收

- 123TV.py 能出分类，不再报缺 bs4。
- 点“筛”选条件，列表立即换成筛选后第 1 页（不是追加）。
- 分类条末尾“🔍 搜索”点一下变蓝底白字选中态，内容区变空态提示；输词搜完点“返回”回到进搜索前那个分类。
- 进小窗后窗体上没有“影视”二字。

## 已知限制

- 本包只补上面 4 个文件；SpiderSheet、SpiderMpvPlayerActivity
  已经在 fix8 里是最新的了，不用再动。
- 未全量编译，以 Actions 编译为准。
