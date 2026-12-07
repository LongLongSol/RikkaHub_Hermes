# 内置字体

## res/font/yati.ttf
方正姚体（FZYaoTi Regular，PostScript 名 FZYTK--GBK1-0，Copyright(c) Founder Corporation 1998），
由仓库所有者自行提供，仅用于空聊天页的欢迎诗句。

- 已按 GB2312 全集（6882 字）做子集，2.0MB，保留了中文标点与 ASCII。
- 字体 `fsType = 8`（可编辑嵌入）。
- **授权提醒**：方正姚体属方正字库商业字体，未获商业授权时不要对外分发含此字体的安装包；
  个人自用不受影响。若需公开分发，改用 OFL 字体并把本文件替换掉即可，代码无需改动。

## 加载优先级
`Mao.ChatEmptyGreeting` 按顺序尝试 `res/font/yati.ttf` → `res/font/greeting_kai.ttf`（可选，默认不带）
→ `FontFamily.Serif`。
