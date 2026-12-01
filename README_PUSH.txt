reading-integration 推送方法（在电脑上的仓库里操作）：
1. git checkout phase0-catvod
2. git checkout -b reading-integration   （已有这个分支就直接 git checkout reading-integration）
3. 把这个 zip 解压到仓库根目录，覆盖同名文件
4. git status 确认只有这些改动
5. git add -A
6. git commit -m "phase12: 完整阅读解析引擎（Legado 规则 + Rhino JS）"
7. git push -u origin reading-integration
然后 GitHub Actions 会自动验编，workflow 是 .github/workflows/build.yml
