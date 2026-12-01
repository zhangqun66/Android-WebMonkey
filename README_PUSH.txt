reading-integration 推送方法（Termux）：
1. cd ~/webmonkey
2. git checkout reading-integration
3. 把这个 zip 解压到仓库根目录，覆盖同名文件
4. git status 确认改动
5. git add -A
6. git commit -m "phase12 fix: 避开系统状态栏"
7. git push
然后 GitHub Actions 会自动验编。
