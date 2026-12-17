---
name: 腕讯
colors:
  panel: "#30223D"
  reading: "#FFD599"
  warning: "#FF977C"
  page-light: "#FAF7F4"
  page-dark: "#1F1924"
typography:
  reading:
    fontFamily: "sans-serif-medium"
    fontSize: "48sp"
    fontWeight: 500
components:
  signal-panel:
    backgroundColor: "{colors.panel}"
    textColor: "{colors.reading}"
---

# 腕讯 Android 界面

## Colors

沿用图标的深梅紫、杏色和珊瑚橙。页面随明暗主题切换暖白或深梅色底。状态同时用文字说明。

## Typography

中文跟随 Android 系统字体。标题 23 sp，分区 19 sp，操作 15 sp。实时读数使用等宽数字，单位 18 sp。

## Components

信号面板圆角 16 dp，读数和预警门槛共用刻度。电脑连接和接收开关独立成组。操作采用原生触摸反馈，目标至少 48 dp。首页保留常用操作，设置和完整事件记录各占一页。
